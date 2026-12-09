// Artwork component that resolves Constellarr /api/v1/... artwork through a shared bounded
// ArtworkBlobCache so Bearer tokens work in <img> tags without leaking tokens into URLs.

import { createContext, useContext, useEffect, useState, type CSSProperties } from "react";
import { ArtworkBlobCache, resolveArtwork } from "../api/artwork";

const ArtworkCacheContext = createContext<ArtworkBlobCache | null>(null);

export function ArtworkCacheProvider({
  cache,
  children,
}: {
  cache: ArtworkBlobCache;
  children: React.ReactNode;
}) {
  return <ArtworkCacheContext.Provider value={cache}>{children}</ArtworkCacheContext.Provider>;
}

interface TvImageProps {
  serverUrl: string;
  token: string;
  src: string | null | undefined;
  alt: string;
  pixelWidth: number;
  className?: string;
  style?: CSSProperties;
  fallbackLabel?: string;
}

export function TvImage({
  serverUrl,
  token,
  src,
  alt,
  pixelWidth,
  className,
  style,
  fallbackLabel,
}: TvImageProps) {
  const cache = useContext(ArtworkCacheContext);
  const [resolvedUrl, setResolvedUrl] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
    const req = resolveArtwork(serverUrl, token, src, pixelWidth);
    if (!req) {
      setResolvedUrl(null);
      return;
    }
    if (Object.keys(req.headers).length === 0 || !cache) {
      setResolvedUrl(req.uri);
      return;
    }

    const controller = new AbortController();
    let active = true;
    void cache.resolveUrl(req, controller.signal).then((url) => {
      if (!active) return;
      setResolvedUrl(url);
      if (!url) setFailed(true);
    });
    return () => {
      active = false;
      controller.abort();
    };
  }, [cache, pixelWidth, serverUrl, src, token]);

  if (!resolvedUrl || failed) {
    return (
      <div
        className={`tv-image-fallback ${className ?? ""}`}
        style={style}
        aria-label={alt}
        role="img"
      >
        <span>{(fallbackLabel ?? alt).trim().slice(0, 2).toUpperCase() || "—"}</span>
      </div>
    );
  }

  return (
    <img
      src={resolvedUrl}
      alt={alt}
      className={className}
      style={style}
      loading="lazy"
      decoding="async"
      onError={() => setFailed(true)}
    />
  );
}
