import React from 'react';

/**
 * Top-down plan of the coach the demo fleet runs (data.sql: 53 seats, 2+2, panoramic front row,
 * WC in row 6, middle door in row 7, five seats across the back). Drawn in the same visual
 * language as the seat map on the trip page, as inline SVG: no request, no third-party footage.
 *
 * The front is on the left, so the coach's right-hand side (doors, WC) is at the top and the
 * driver sits bottom left, as on a left-hand-drive coach.
 */

const ROWS = 14;
const ROW_PITCH = 50;
const SEAT_W = 40;
const SEAT_H = 34;
const FIRST_ROW_X = 104;
// Same column order as the trip page seat map: left window, left aisle, right aisle, right window.
const SEAT_Y = [174, 136, 64, 26];
const BACK_ROW_Y = [26, 63, 100, 137, 174];

type Cell = 'seat' | 'panoramic' | 'wc' | 'door';

function rowCells(row: number): Cell[] {
  if (row === 1) return ['panoramic', 'panoramic', 'panoramic', 'panoramic'];
  if (row === 6) return ['seat', 'seat', 'wc', 'wc'];
  if (row === 7) return ['seat', 'seat', 'door', 'door'];
  return ['seat', 'seat', 'seat', 'seat'];
}

const Seat: React.FC<{ x: number; y: number; panoramic?: boolean; height?: number }> = ({
  x,
  y,
  panoramic = false,
  height = SEAT_H,
}) => (
  <g className={`deck-seat${panoramic ? ' panoramic' : ''}`}>
    <rect x={x} y={y} width={SEAT_W} height={height} rx="7" />
    {/* Backrest, towards the rear of the coach */}
    <rect className="deck-seat-back" x={x + SEAT_W - 9} y={y + 3} width="6" height={height - 6} rx="3" />
  </g>
);

export const CoachDeckPlan: React.FC = () => {
  const backRowX = FIRST_ROW_X + (ROWS - 1) * ROW_PITCH;

  return (
    <svg
      className="coach-deck-plan"
      viewBox="0 0 830 236"
      role="img"
      aria-labelledby="coach-deck-plan-title"
    >
      <title id="coach-deck-plan-title">
        Seating plan of the coach: 53 seats in a 2+2 layout with a panoramic front row, an on-board
        WC and a middle door.
      </title>

      {/* Body */}
      <rect className="deck-body" x="6" y="6" width="818" height="224" rx="40" />
      <path className="deck-windscreen" d="M 22 34 Q 14 118 22 202" />

      {/* Driver's cab */}
      <line className="deck-divider" x1="88" y1="12" x2="88" y2="224" />
      <rect className="deck-fixture" x="30" y="34" width="44" height="52" rx="8" />
      <text className="deck-label" x="52" y="65" textAnchor="middle">Door</text>
      <circle className="deck-wheel" cx="52" cy="166" r="17" />
      <circle className="deck-wheel-hub" cx="52" cy="166" r="5" />
      <line className="deck-wheel" x1="35" y1="166" x2="69" y2="166" />

      {/* Aisle */}
      <rect className="deck-aisle" x="96" y="104" width={backRowX - 104} height="28" rx="6" />

      {Array.from({ length: ROWS - 1 }, (_, index) => {
        const row = index + 1;
        const x = FIRST_ROW_X + index * ROW_PITCH;
        const cells = rowCells(row);
        return (
          <g key={row}>
            {cells.map((cell, column) => {
              if (cell === 'seat' || cell === 'panoramic') {
                return <Seat key={column} x={x} y={SEAT_Y[column]} panoramic={cell === 'panoramic'} />;
              }
              // WC and door take the whole right-hand pair; draw them once.
              if (column !== 2) return null;
              return (
                <g key={column}>
                  <rect className="deck-fixture" x={x} y={SEAT_Y[3]} width={SEAT_W} height={72} rx="7" />
                  <text className="deck-label" x={x + SEAT_W / 2} y={SEAT_Y[3] + 40} textAnchor="middle">
                    {cell === 'wc' ? 'WC' : 'Door'}
                  </text>
                </g>
              );
            })}
          </g>
        );
      })}

      {/* Back row: five seats across, including the aisle position */}
      {BACK_ROW_Y.map((y) => (
        <Seat key={y} x={backRowX} y={y} height={31} />
      ))}
    </svg>
  );
};

export default CoachDeckPlan;
