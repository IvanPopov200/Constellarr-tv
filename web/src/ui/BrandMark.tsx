// Exact 6-star constellation mark mirrored from app/src/main/java/app/constellarr/tv/core/ui/BrandMark.kt.

import type { CSSProperties } from "react";

interface BrandMarkProps {
  size?: number;
  color?: string;
  style?: CSSProperties;
}

export function ConstellarrBrandMark({
  size = 44,
  color = "var(--color-foreground)",
  style,
}: BrandMarkProps) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      aria-hidden="true"
      style={style}
    >
      <path
        d="M5 6 L12 4 L18 8 M5 6 L9 13 L15 17 L18 8 M15 17 L20 15"
        stroke={color}
        strokeOpacity={0.5}
        strokeWidth={0.9}
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      <circle cx={5} cy={6} r={1.4} fill={color} />
      <circle cx={12} cy={4} r={1.1} fill={color} />
      <circle cx={18} cy={8} r={1.6} fill={color} />
      <circle cx={9} cy={13} r={1.2} fill={color} />
      <circle cx={15} cy={17} r={1.4} fill={color} />
      <circle cx={20} cy={15} r={1.0} fill={color} />
    </svg>
  );
}
