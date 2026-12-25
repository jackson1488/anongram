import jsQR from 'jsqr';

interface BarcodeDetectorLike {
  detect(source: HTMLVideoElement): Promise<Array<{ rawValue?: string }>>;
}

type BarcodeDetectorCtor = new (opts?: { formats?: string[] }) => BarcodeDetectorLike;

function getBarcodeDetectorCtor(): BarcodeDetectorCtor | undefined {
  return (window as unknown as { BarcodeDetector?: BarcodeDetectorCtor }).BarcodeDetector;
}

function decodeWithJsQr(video: HTMLVideoElement, canvas: HTMLCanvasElement): string | null {
  const width = video.videoWidth;
  const height = video.videoHeight;
  if (width < 16 || height < 16) return null;
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) return null;
  ctx.drawImage(video, 0, 0, width, height);
  const image = ctx.getImageData(0, 0, width, height);
  const result = jsQR(image.data, image.width, image.height, { inversionAttempts: 'attemptBoth' });
  const value = result?.data?.trim();
  return value || null;
}

export async function decodeQrFromVideo(
  video: HTMLVideoElement,
  canvas: HTMLCanvasElement,
): Promise<string | null> {
  const DetectorCtor = getBarcodeDetectorCtor();
  if (DetectorCtor) {
    try {
      const detector = new DetectorCtor({ formats: ['qr_code'] });
      const codes = await detector.detect(video);
      const value = codes.find((code) => code.rawValue?.trim())?.rawValue?.trim();
      if (value) return value;
    } catch {
      // Fall through to jsQR when BarcodeDetector is missing a frame or unsupported.
    }
  }
  return decodeWithJsQr(video, canvas);
}

export function startQrScanLoop(
  video: HTMLVideoElement,
  onDetect: (value: string) => void,
  intervalMs = 280,
): () => void {
  const canvas = document.createElement('canvas');
  let stopped = false;
  let busy = false;
  const timer = window.setInterval(() => {
    if (stopped || busy || video.readyState < 2) return;
    busy = true;
    void decodeQrFromVideo(video, canvas)
      .then((value) => {
        if (!stopped && value) onDetect(value);
      })
      .finally(() => {
        busy = false;
      });
  }, intervalMs);
  return () => {
    stopped = true;
    window.clearInterval(timer);
  };
}
