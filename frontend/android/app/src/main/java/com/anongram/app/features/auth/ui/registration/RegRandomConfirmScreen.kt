package com.anongram.app.features.auth.ui.registration

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton
import java.security.SecureRandom

/**
 * Шаг 4: Случайная проверка 4 слов (заголовок в единой размытой шапке сверху).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RegRandomConfirmScreen(
    seedPhrase: SeedPhrase,
    onPassed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val errorColor = MaterialTheme.colorScheme.error

    var roundSeed by remember { mutableIntStateOf(0) }
    var quizIndices by remember {
        mutableStateOf(Bip39DictionaryRuEn.pickRandomQuizIndices(4))
    }
    val selectedAnswers = remember(roundSeed) { mutableStateMapOf<Int, String>() }
    var showError by remember { mutableStateOf(false) }

    val optionsPerIndex = remember(quizIndices, roundSeed, seedPhrase) {
        val dict = Bip39DictionaryRuEn.wordsFor(seedPhrase.language, context)
        val rng = SecureRandom()
        quizIndices.associateWith { wordIdx ->
            val target = seedPhrase.wordAt(wordIdx)
            val distractors = mutableSetOf<String>()
            while (distractors.size < 3) {
                val candidate = dict[rng.nextInt(dict.size)]
                if (candidate != target) distractors += candidate
            }
            (distractors + target).shuffled(rng)
        }
    }

    val allSelected = quizIndices.all { selectedAnswers[it] != null }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = strings.quizSubtitle,
                color = scheme.textSecondary,
                fontSize = 14.sp,
                lineHeight = 19.sp
            )

            if (showError) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = strings.quizWrongReshuffled,
                    color = errorColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            quizIndices.forEach { wordIdx ->
                val options = optionsPerIndex[wordIdx].orEmpty()
                val chosen = selectedAnswers[wordIdx]

                Text(
                    text = "${strings.quizPromptPrefix}$wordIdx",
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    options.forEach { candidate ->
                        val isSelected = chosen == candidate
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = if (isSelected) scheme.accent else scheme.islandBg,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isSelected) scheme.accent else scheme.islandBorder
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .clickable {
                                    selectedAnswers[wordIdx] = candidate
                                    showError = false
                                }
                        ) {
                            Text(
                                text = candidate,
                                color = if (isSelected) scheme.onAccent else scheme.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        CleanCapsuleButton(
            text = strings.quizContinueButton,
            enabled = allSelected,
            onClick = {
                val allMatch = quizIndices.all { idx ->
                    Bip39DictionaryRuEn.normalizeWord(selectedAnswers[idx].orEmpty()) ==
                        Bip39DictionaryRuEn.normalizeWord(seedPhrase.wordAt(idx))
                }
                if (!allMatch) {
                    showError = true
                    quizIndices = Bip39DictionaryRuEn.pickRandomQuizIndices(4)
                    roundSeed++
                } else {
                    onPassed()
                }
            }
        )
    }
}
