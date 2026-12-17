import { DiscoveryApi, type ApiClient } from "../api";
import { useEffect, useState } from "react";
import { TvButton } from "./TvPrimitives";

export function ExternalButton({ label, url }: {label: string; url: string}) {
  const [unavailable, setUnavailable] = useState(false);
  return <TvButton label={unavailable ? url : label} onClick={() => {
    const page = window.open(url, "_blank");
    if (page) page.opener = null;
    else setUnavailable(true);
  }} />;
}

export function TrailerButton({ videoKey }: {videoKey?: string}) {
  if (!videoKey || !/^[a-zA-Z0-9_-]{11}$/.test(videoKey)) return null;
  return <ExternalButton label="Trailer" url={`https://www.youtube.com/watch?v=${videoKey}`} />;
}

export function LibraryTrailer({ client, type, imdbId }: {client: ApiClient; type: string; imdbId: string}) {
  const [key, setKey] = useState<string>();
  useEffect(() => {
    setKey(undefined);
    if (!imdbId) return;
    const controller = new AbortController();
    void DiscoveryApi.getTitleByImdb(client, type, imdbId, controller.signal).then(result => {
      if (!controller.signal.aborted) setKey(result.trailers?.[0]?.key);
    }, () => {});
    return () => controller.abort();
  }, [client, type, imdbId]);
  return <TrailerButton videoKey={key} />;
}
