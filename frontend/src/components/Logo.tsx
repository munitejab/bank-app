export default function Logo({ size = 32 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 32 32" aria-hidden="true">
      <defs>
        <linearGradient id="lg" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor="#f5d78e" />
          <stop offset="1" stopColor="#c9972b" />
        </linearGradient>
      </defs>
      <rect width="32" height="32" rx="8" fill="#0b1f3a" />
      <path d="M6 22l2-9 5 4 3-8 3 8 5-4 2 9z" fill="url(#lg)" />
      <rect x="6" y="24" width="20" height="2" rx="1" fill="url(#lg)" />
    </svg>
  );
}
