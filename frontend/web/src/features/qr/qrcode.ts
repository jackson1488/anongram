/**
 * Full-payload QR encoder for AnonGram URIs.
 * Uses the `qrcode` library so contact and device-link payloads are never truncated.
 */
import QRCode from 'qrcode';
import './qr.css';

export function encodeQrMatrix(text: string, errorCorrectionLevel: 'M' | 'H' = 'H'): boolean[][] {
  const qr = QRCode.create(text, { errorCorrectionLevel });
  const n = qr.modules.size;
  const matrix: boolean[][] = [];
  for (let r = 0; r < n; r++) {
    const row: boolean[] = [];
    for (let c = 0; c < n; c++) {
      row.push(Boolean(qr.modules.get(r, c)));
    }
    matrix.push(row);
  }
  return matrix;
}

export function createQrSvg(text: string, quietZone = 2): SVGSVGElement {
  const matrix = encodeQrMatrix(text, 'M');
  const n = matrix.length;
  const total = n + quietZone * 2;

  const paths: string[] = [];
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      if (matrix[r][c]) {
        paths.push(`M${c + quietZone},${r + quietZone}h1v1h-1z`);
      }
    }
  }

  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', `0 0 ${total} ${total}`);
  svg.setAttribute('class', 'ag-qr-svg');
  svg.setAttribute('shape-rendering', 'crispEdges');
  svg.setAttribute('aria-label', 'AnonGram QR Code');

  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', paths.join(''));
  path.setAttribute('fill', 'currentColor');
  svg.appendChild(path);

  return svg;
}

const SVG_NS = 'http://www.w3.org/2000/svg';

function makeSvgEl<K extends keyof SVGElementTagNameMap>(
  tag: K,
  attrs: Record<string, string | number>,
): SVGElementTagNameMap[K] {
  const node = document.createElementNS(SVG_NS, tag);
  for (const [k, v] of Object.entries(attrs)) {
    node.setAttribute(k, String(v));
  }
  return node;
}

/**
 * Canonical 42px circular center badge with the AnonGram Stealth Shield + Paper-Plane SVG,
 * matching Android `CleanLoginQrCard` (`AuthUiComponents.kt`).
 */
export function createStealthQrOverlayBadge(): HTMLElement {
  const badge = document.createElement('div');
  badge.className = 'ag-qr-center-badge';
  badge.setAttribute('aria-hidden', 'true');

  const icon = makeSvgEl('svg', {
    width: 22,
    height: 22,
    viewBox: '0 0 24 24',
    fill: 'none',
    stroke: 'currentColor',
    'stroke-width': 2,
    'stroke-linecap': 'round',
    'stroke-linejoin': 'round',
  });
  icon.appendChild(
    makeSvgEl('path', {
      d: 'M12 22C12 22 20 18 20 12V5L12 2L4 5V12C4 18 12 22 12 22Z',
    }),
  );
  icon.appendChild(
    makeSvgEl('path', {
      d: 'M7 11L17 7L13 17L11 13L7 11Z',
    }),
  );

  badge.appendChild(icon);
  return badge;
}

export interface ThemedQrCardOptions {
  size?: number;
  showCenterShield?: boolean;
}

/**
 * Renders a themed rounded QR card matching Android `CleanLoginQrCard` (`AuthUiComponents.kt`) 1:1:
 * rounded 28px light-contrast frame, rounded finder patterns, rounded module dots,
 * circular center cutout (`r = n * 0.12`), and centered Stealth Shield + Paper-Plane badge.
 * Error correction H keeps the payload readable with the center shield.
 */
export function createThemedQrCard(payload: string, opts?: ThemedQrCardOptions): HTMLElement {
  const size = opts?.size ?? 220;
  const showCenterShield = opts?.showCenterShield ?? true;

  const matrix = encodeQrMatrix(payload, showCenterShield ? 'H' : 'M');
  const n = matrix.length;

  const frame = document.createElement('div');
  frame.className = 'ag-qr-card-frame';
  if (opts?.size !== undefined) {
    frame.style.width = `${size}px`;
    frame.style.height = `${size}px`;
  } else {
    frame.classList.add('is-fluid');
  }

  const svg = makeSvgEl('svg', {
    viewBox: `0 0 ${n} ${n}`,
    class: 'ag-qr-card-svg',
    role: 'img',
    'aria-label': 'AnonGram QR Code',
  });

  const finders: ReadonlyArray<readonly [number, number]> = [
    [0, 0],
    [n - 7, 0],
    [0, n - 7],
  ];
  for (const [fx, fy] of finders) {
    svg.appendChild(
      makeSvgEl('rect', {
        x: fx,
        y: fy,
        width: 7,
        height: 7,
        rx: 1.15,
        fill: 'currentColor',
      }),
    );
    svg.appendChild(
      makeSvgEl('rect', {
        x: fx + 1,
        y: fy + 1,
        width: 5,
        height: 5,
        rx: 0.75,
        fill: 'var(--ag-qr-surface)',
      }),
    );
    svg.appendChild(
      makeSvgEl('rect', {
        x: fx + 2,
        y: fy + 2,
        width: 3,
        height: 3,
        rx: 0.55,
        fill: 'currentColor',
      }),
    );
  }

  const centerCoord = n / 2;
  const cutoutRadiusSq = Math.pow(n * 0.12, 2);
  const dotGap = 0.04;
  const dotSize = 1 - dotGap * 2;

  const dotsGroup = makeSvgEl('g', { fill: 'currentColor' });
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      const inTopLeft = c < 8 && r < 8;
      const inTopRight = c >= n - 8 && r < 8;
      const inBottomLeft = c < 8 && r >= n - 8;
      if (inTopLeft || inTopRight || inBottomLeft) continue;

      if (showCenterShield) {
        const dx = c + 0.5 - centerCoord;
        const dy = r + 0.5 - centerCoord;
        if (dx * dx + dy * dy <= cutoutRadiusSq) continue;
      }

      if (matrix[r][c]) {
        dotsGroup.appendChild(
          makeSvgEl('rect', {
            x: (c + dotGap).toFixed(2),
            y: (r + dotGap).toFixed(2),
            width: dotSize.toFixed(2),
            height: dotSize.toFixed(2),
            rx: '0.22',
          }),
        );
      }
    }
  }
  svg.appendChild(dotsGroup);
  frame.appendChild(svg);

  if (showCenterShield) {
    frame.appendChild(createStealthQrOverlayBadge());
  }

  return frame;
}
