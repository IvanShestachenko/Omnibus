import React from 'react';
import { LOGO_SPEED_LINES, LOGO_VIEWBOX, LOGO_WORD } from './omnibusLogoPaths';

/**
 * The Omnibus logo as inline SVG. On page load the speed lines stretch out of the O one after
 * another; hovering or focusing the logo link makes them streak, like the coach pulling away.
 * Both are CSS-only (Header.css) and switched off for visitors who prefer reduced motion.
 */
export const OmnibusLogo: React.FC = () => (
  <svg className="logo-image omnibus-logo" viewBox={LOGO_VIEWBOX} role="img" aria-label="Omnibus">
    <g className="omnibus-logo-lines">
      {LOGO_SPEED_LINES.map((d, index) => (
        <path
          key={d}
          d={d}
          className="omnibus-logo-line"
          style={{ '--line': index } as React.CSSProperties}
        />
      ))}
    </g>
    <path className="omnibus-logo-word" d={LOGO_WORD} fillRule="evenodd" />
  </svg>
);

export default OmnibusLogo;
