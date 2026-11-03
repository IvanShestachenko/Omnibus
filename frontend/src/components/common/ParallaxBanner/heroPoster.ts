// The hero's still frame: the parallax scene as the WebGL shader draws its first frame, flattened
// into one image. It is what the visitor sees first (and the largest contentful paint), and all
// they see without WebGL or with reduced motion.
//
// Kept free of asset imports so vite.config.ts can read it too: the build injects a preload for
// exactly this srcset into index.html, and the preload is only reused if the two match.

export const HERO_POSTER_WIDTH = 3608;
export const HERO_POSTER_HEIGHT = 1184;
export const HERO_POSTER_SIZES = '100vw';

const WIDTHS = [640, 960, 1280, 1920, 2560, 3608];

function srcSet(format: 'avif' | 'webp'): string {
  return WIDTHS.map((width) => `/hero/poster-${width}.${format} ${width}w`).join(', ');
}

export const HERO_POSTER_AVIF_SRCSET = srcSet('avif');
export const HERO_POSTER_WEBP_SRCSET = srcSet('webp');
export const HERO_POSTER_FALLBACK_SRC = '/hero/poster-1280.webp';

/**
 * Inline script for index.html. The home page is a lazy route, so without this the poster is
 * only requested after the main bundle and the route chunk have run. Other routes skip it.
 */
export function heroPreloadScript(): string {
  return `if (location.pathname === '/') {
  const link = document.createElement('link');
  link.rel = 'preload';
  link.as = 'image';
  link.type = 'image/avif';
  link.setAttribute('imagesrcset', ${JSON.stringify(HERO_POSTER_AVIF_SRCSET)});
  link.setAttribute('imagesizes', ${JSON.stringify(HERO_POSTER_SIZES)});
  link.setAttribute('fetchpriority', 'high');
  document.head.appendChild(link);
}`;
}
