package com.anongram.app.features.chats.media.voice.stt.tinyasr

import android.content.Context
import android.net.Uri
import com.anongram.app.features.chats.media.voice.stt.AudioPcmDecoder
import com.anongram.app.features.settings.modules.data.TinyAsrSettings
import com.anongram.app.features.settings.modules.data.TinyAsrSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

enum class LiveTranscriptionPhase {
    IDLE, PREPARING, LISTENING, FINISHING, COMPLETE, MODEL_MISSING, ERROR
}

data class LiveTranscriptionState(
    val phase: LiveTranscriptionPhase = LiveTranscriptionPhase.IDLE,
    val confirmedText: String = "",
    val partialText: String = "",
    val language: String? = null,
    val error: String? = null,
) {
    val text: String get() = joinTranscript(confirmedText, partialText)
}

internal class TinyAsrUnavailable(val code: String) : Exception(code)

private val tinyInferenceDispatcher = Dispatchers.IO.limitedParallelism(1)

private const val MODEL_MISSING = "model_missing"
private const val NATIVE_MISSING = "native_missing"
private const val NATIVE_ERROR = "native_error"
private const val AUDIO_OVERFLOW = "audio_queue_overflow"
private const val SAMPLE_RATE = 16_000
private const val PCM_CHUNK = 3_200
private const val MAX_QUEUED_CHUNKS = 1800 // Up to 90 s of 50 ms PCM frames while a model downloads.
private const val MAX_QUEUED_SAMPLES = SAMPLE_RATE * 90 // Bounded ~5.8 MB of float PCM during on-demand downloads.
private const val DETECT_FIRST_SAMPLES = SAMPLE_RATE * 2
private const val DETECT_MAX_SAMPLES = SAMPLE_RATE * 6
private const val DETECT_STEP_SAMPLES = SAMPLE_RATE

/** Each run owns its native handles and queue; the mic callback only copies and trySends PCM. */
class LiveTranscriptionController(private val scope: CoroutineScope) {
    private class Run(val initial: LiveTranscriptionState, val selectedLanguage: String?) {
        val queue = Channel<FloatArray>(MAX_QUEUED_CHUNKS)
        val overflow = AtomicBoolean(false)
        val queuedSamples = AtomicInteger(0)
        val finishing = AtomicBoolean(false)
        lateinit var job: Job
        var latestRaw: LiveTranscriptionState = initial
        var manualEdit: LiveTranscriptManualEdit? = null
    }

    private val lock = Any()
    @Volatile private var active: Run? = null
    private val mutableState = MutableStateFlow(LiveTranscriptionState())
    val state: StateFlow<LiveTranscriptionState> = mutableState.asStateFlow()

    fun start(context: Context, languageOverride: String? = null, appendToExisting: Boolean = false) {
        val app = context.applicationContext
        TinyAsrSettingsStore.ensureInitialized(app)
        val settings = TinyAsrSettingsStore.state.value
        synchronized(lock) {
            active?.let { previous -> previous.queue.cancel(); previous.job.cancel() }
            val oldState = if (appendToExisting) mutableState.value else LiveTranscriptionState()
            val prefix = oldState.text
            val selected = resolveLanguageOverride(languageOverride, settings, oldState.language)
            val initial = LiveTranscriptionState(
                phase = LiveTranscriptionPhase.PREPARING,
                confirmedText = prefix,
                language = selected,
            )
            val run = Run(initial, selected)
            run.job = scope.launch(tinyInferenceDispatcher, start = CoroutineStart.LAZY) {
                executeRun(app, settings, run)
            }
            active = run
            mutableState.value = initial
            run.job.start()
        }
    }

    /** Input must be 16 kHz mono float PCM in [-1,1]. Never blocks or retains a caller's mutable buffer. */
    fun offerPcm(pcm: FloatArray) {
        val run = active ?: return
        if (run.finishing.get() || run.overflow.get()) return
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(offset + PCM_CHUNK, pcm.size)
            val count = end - offset
            if (run.queuedSamples.addAndGet(count) > MAX_QUEUED_SAMPLES) {
                run.queuedSamples.addAndGet(-count)
                if (run.overflow.compareAndSet(false, true)) run.queue.close()
                return
            }
            val result = run.queue.trySend(pcm.copyOfRange(offset, end))
            if (result.isFailure) {
                run.queuedSamples.addAndGet(-count)
                if (!result.isClosed && run.overflow.compareAndSet(false, true)) run.queue.close()
                return
            }
            offset = end
        }
    }

    /** Drain all accepted PCM before finalizing; safe to call on a restored/non-recording draft. */
    suspend fun finish(): String {
        val run = synchronized(lock) {
            val current = active ?: return mutableState.value.text
            current.finishing.set(true)
            current.queue.close()
            if (mutableState.value.phase == LiveTranscriptionPhase.LISTENING) {
                mutableState.value = mutableState.value.copy(phase = LiveTranscriptionPhase.FINISHING)
            }
            current
        }
        // A download may have begun while the user was dictating. Do not hold their
        // voice draft/send action hostage to a model download; the complete audio is
        // recorded independently and can be recognized later using the explicit full pass.
        if (state.value.phase == LiveTranscriptionPhase.PREPARING) {
            val finished = withTimeoutOrNull(5_000) { run.job.join(); true } ?: false
            if (!finished && state.value.phase == LiveTranscriptionPhase.PREPARING) {
                synchronized(lock) {
                    if (active === run) {
                        active = null
                        mutableState.value = mutableState.value.copy(
                            phase = LiveTranscriptionPhase.ERROR, error = "preparation_timeout")
                        run.job.cancel()
                        run.queue.cancel()
                    }
                }
            } else if (!finished) {
                run.job.join()
            }
        } else {
            run.job.join()
        }
        return mutableState.value.text
    }

    fun cancel() {
        synchronized(lock) {
            val previous = active
            active = null
            previous?.queue?.cancel()
            previous?.job?.cancel()
            mutableState.value = LiveTranscriptionState()
        }
    }

    /** Stop a background finalization, keeping the latest available recognition.
     * A subsequent resume starts a new session with that text as its prefix. */
    fun freeze() {
        synchronized(lock) {
            val current=active
            val saved=mutableState.value
            active=null
            current?.queue?.cancel()
            current?.job?.cancel()
            mutableState.value=saved.copy(phase=LiveTranscriptionPhase.COMPLETE,
                confirmedText=saved.text,partialText="")
        }
    }

    fun editLiveText(text:String,previous:String) {
        synchronized(lock) {
            val run=active
            if(run==null) {
                mutableState.value=mutableState.value.copy(confirmedText=text,partialText="")
            } else {
                run.manualEdit=LiveTranscriptManualEdit.capture(text,previous,mutableState.value.text,run.latestRaw)
                mutableState.value=run.manualEdit!!.apply(run.latestRaw)
            }
        }
    }

    /** Restore persisted draft text, or manually edit a paused/finalized transcript. */
    fun setText(text: String, language: String? = null) {
        synchronized(lock) {
            if (active != null) return
            mutableState.value = LiveTranscriptionState(
                phase = if (text.isBlank()) LiveTranscriptionPhase.IDLE else LiveTranscriptionPhase.COMPLETE,
                confirmedText = text,
                language = language ?: mutableState.value.language,
            )
        }
    }

    /** Explicit improvement is a full local pass. Never changes an edited draft by itself. */
    private fun publish(run: Run, value: LiveTranscriptionState) {
        synchronized(lock) {
            if(active===run) {
                run.latestRaw=value
                mutableState.value=run.manualEdit?.apply(value)?:value
            }
        }
    }

    private suspend fun executeRun(context: Context, settings: TinyAsrSettings, run: Run) {
        val transcript = TinyTranscriptAccumulator(run.initial.confirmedText, settings.punctuation)
        var language = run.selectedLanguage
        var model = 0L
        var session = 0L
        var lid = 0L
        fun update(phase: LiveTranscriptionPhase, error: String? = null) = publish(run,
            LiveTranscriptionState(phase, transcript.confirmedText, transcript.partialText, language, error))
        fun consume(json: String?) {
            if (json != null) TinyAsrTranscriptJson.events(json).forEach(transcript::apply)
            update(if (run.finishing.get()) LiveTranscriptionPhase.FINISHING else LiveTranscriptionPhase.LISTENING)
        }
        try {
            ensureNative(context, true)
            val buffered = mutableListOf<FloatArray>()
            if (language == null) {
                val files = TinyAsrAssets.ensureLid(context, true) ?: throw TinyAsrUnavailable(MODEL_MISSING)
                lid = TinyAsrNative.loadLid(files.lid, files.vad)
                check(lid != 0L)
                var bufferedCount = 0
                var nextDetect = DETECT_FIRST_SAMPLES
                for (pcm in run.queue) {
                    run.queuedSamples.addAndGet(-pcm.size)
                    buffered.add(pcm)
                    bufferedCount += pcm.size
                    if (bufferedCount >= nextDetect) {
                        language = identify(lid, concatenate(buffered, bufferedCount))
                        if (language != null || bufferedCount >= DETECT_MAX_SAMPLES) break
                        nextDetect += DETECT_STEP_SAMPLES
                    }
                }
                if (language == null && bufferedCount > 0) language = identify(lid, concatenate(buffered, bufferedCount))
                if (bufferedCount == 0) {
                    update(if (run.overflow.get()) LiveTranscriptionPhase.ERROR else LiveTranscriptionPhase.COMPLETE,
                        if (run.overflow.get()) AUDIO_OVERFLOW else null)
                    return
                }
                if (language == null) language = fallbackLanguage(settings)
                TinyAsrNative.freeLid(lid)
                lid = 0L
            }
            val selected = checkNotNull(language)
            update(LiveTranscriptionPhase.PREPARING)
            val files = TinyAsrAssets.ensureReady(context, selected, true)
                ?: throw TinyAsrUnavailable(MODEL_MISSING)
            coroutineContext.ensureActive()
            model = TinyAsrNative.loadModel(files.model, files.vad, files.para.takeIf { settings.punctuation })
            check(model != 0L)
            session = TinyAsrNative.startSession(model, selected)
            check(session != 0L)
            for (pcm in buffered) {
                coroutineContext.ensureActive()
                consume(TinyAsrNative.push(session, pcm))
            }
            buffered.clear()
            update(if (run.finishing.get()) LiveTranscriptionPhase.FINISHING else LiveTranscriptionPhase.LISTENING)
            for (pcm in run.queue) {
                run.queuedSamples.addAndGet(-pcm.size)
                coroutineContext.ensureActive()
                consume(TinyAsrNative.push(session, pcm))
            }
            update(LiveTranscriptionPhase.FINISHING)
            consume(TinyAsrNative.finish(session))
            transcript.finish()
            update(if (run.overflow.get()) LiveTranscriptionPhase.ERROR else LiveTranscriptionPhase.COMPLETE,
                if (run.overflow.get()) AUDIO_OVERFLOW else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TinyAsrUnavailable) {
            update(LiveTranscriptionPhase.MODEL_MISSING, e.code)
        } catch (_: Exception) {
            update(LiveTranscriptionPhase.ERROR, NATIVE_ERROR)
        } catch (_: LinkageError) {
            update(LiveTranscriptionPhase.ERROR, NATIVE_ERROR)
        } finally {
            if (session != 0L) runCatching { TinyAsrNative.freeSession(session) }
            if (model != 0L) runCatching { TinyAsrNative.freeModel(model) }
            if (lid != 0L) runCatching { TinyAsrNative.freeLid(lid) }
            run.queue.cancel()
            synchronized(lock) { if (active === run) active = null }
        }
    }
}

private fun resolveLanguageOverride(
    override: String?, settings: TinyAsrSettings, previouslyDetected: String? = null
): String? = when {
    override.equals("auto", ignoreCase = true) -> null
    override != null -> TinyAsrAssets.normalizeLanguage(override)
    !settings.autoLanguage -> fallbackLanguage(settings)
    else -> previouslyDetected?.let(TinyAsrAssets::normalizeLanguage)
}
private fun fallbackLanguage(settings: TinyAsrSettings): String =
    TinyAsrAssets.normalizeLanguage(settings.language)
        ?: TinyAsrAssets.normalizeLanguage(Locale.getDefault().toLanguageTag()) ?: "en"

private fun concatenate(chunks: List<FloatArray>, count: Int): FloatArray {
    val output = FloatArray(count)
    var position = 0
    for (chunk in chunks) {
        chunk.copyInto(output, position)
        position += chunk.size
    }
    return output
}

private suspend fun ensureNative(context: Context, allowDownload: Boolean) {
    val path = TinyAsrModuleManager.ensureNative(context, allowDownload) ?: throw TinyAsrUnavailable(NATIVE_MISSING)
    coroutineContext.ensureActive()
    TinyAsrNative.ensureLoaded(path)
}

private fun identify(lid: Long, pcm: FloatArray): String? =
    TinyAsrNative.identifyLid(lid, pcm, TinyAsrAssets.languages.joinToString(","))
        ?.let(TinyAsrAssets::normalizeLanguage)

/** Same offline engine for existing encrypted media resolver URI and recording draft. */
internal object TinyAsrRecordedTranscription {
    suspend fun transcribe(
        context: Context,
        audioUri: String,
        languageOverride: String? = null,
        onPartial: suspend (String) -> Unit = {},
    ): String = withContext(tinyInferenceDispatcher) {
        val app = context.applicationContext
        TinyAsrSettingsStore.ensureInitialized(app)
        val settings = TinyAsrSettingsStore.state.value
        ensureNative(app, true)
        var language = resolveLanguageOverride(languageOverride, settings)
        var lid = 0L
        var model = 0L
        var file = 0L
        val buffered = mutableListOf<FloatArray>()
        var bufferedCount = 0
        var nextDetect = DETECT_FIRST_SAMPLES
        val transcript = TinyTranscriptAccumulator(punctuation = settings.punctuation)

        suspend fun drain() {
            while (true) {
                coroutineContext.ensureActive()
                val json = TinyAsrNative.nextFile(file) ?: break
                val words = TinyAsrTranscriptJson.words(json)
                if (words.isNotEmpty()) {
                    transcript.apply(TinyEvent.Commit(words))
                    onPartial(transcript.confirmedText)
                }
            }
        }

        suspend fun push(pcm: FloatArray) {
            coroutineContext.ensureActive()
            TinyAsrNative.pushFile(file, pcm)
            drain()
        }

        suspend fun beginFile(selected: String) {
            if (lid != 0L) {
                TinyAsrNative.freeLid(lid)
                lid = 0L
            }
            val files = TinyAsrAssets.ensureReady(app, selected, true)
                ?: throw TinyAsrUnavailable(MODEL_MISSING)
            coroutineContext.ensureActive()
            model = TinyAsrNative.loadModel(files.model, files.vad, files.para.takeIf { settings.punctuation })
            check(model != 0L)
            file = TinyAsrNative.startFile(model, selected)
            check(file != 0L)
            for (chunk in buffered) push(chunk)
            buffered.clear()
        }

        try {
            if (language == null) {
                val files = TinyAsrAssets.ensureLid(app, true)
                    ?: throw TinyAsrUnavailable(MODEL_MISSING)
                lid = TinyAsrNative.loadLid(files.lid, files.vad)
                check(lid != 0L)
            } else {
                beginFile(checkNotNull(language))
            }

            // Stream decoded encrypted media directly into the model. Only the short
            // beginning used for offline language identification is kept in RAM.
            AudioPcmDecoder.streamTo16kMonoPcm(app, audioUri) { pcm ->
                if (file != 0L) {
                    push(pcm)
                } else {
                    buffered.add(pcm)
                    bufferedCount += pcm.size
                    if (bufferedCount >= nextDetect) {
                        language = identify(lid, concatenate(buffered, bufferedCount))
                        if (language != null || bufferedCount >= DETECT_MAX_SAMPLES) {
                            beginFile(language ?: fallbackLanguage(settings))
                        } else {
                            nextDetect += DETECT_STEP_SAMPLES
                        }
                    }
                }
            }

            if (file == 0L) {
                if (bufferedCount == 0) return@withContext ""
                language = identify(lid, concatenate(buffered, bufferedCount))
                beginFile(language ?: fallbackLanguage(settings))
            }
            TinyAsrNative.finishFile(file)
            drain()
            transcript.confirmedText
        } finally {
            if (file != 0L) runCatching { TinyAsrNative.freeFile(file) }
            if (model != 0L) runCatching { TinyAsrNative.freeModel(model) }
            if (lid != 0L) runCatching { TinyAsrNative.freeLid(lid) }
        }
    }
}
