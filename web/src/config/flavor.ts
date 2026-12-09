import type { TargetPlatform } from "../platform/types";

export interface FlavorConfig {
  platform: TargetPlatform;
  storeEdition: boolean;
  appVersion: string;
  features: {
    explore: boolean;
    requests: boolean;
    downloads: boolean;
  };
}

export function createFlavorConfig(
  platform: TargetPlatform = __CONSTELLARR_PLATFORM__,
  storeEdition: boolean = __CONSTELLARR_STORE_EDITION__,
  appVersion: string = __CONSTELLARR_APP_VERSION__,
): FlavorConfig {
  return {
    platform,
    storeEdition,
    appVersion,
    features: {
      // Official LG Seller Lounge & Samsung TV Seller Office builds compile out
      // Downloads (Usenet/Torrents/indexers) and Explore/Requests to remain a clean BYO-media client.
      explore: !storeEdition,
      requests: !storeEdition,
      downloads: !storeEdition,
    },
  };
}

export const FLAVOR: FlavorConfig = {
  platform: __CONSTELLARR_PLATFORM__,
  storeEdition: __CONSTELLARR_STORE_EDITION__,
  appVersion: __CONSTELLARR_APP_VERSION__,
  features: {
    explore: !__CONSTELLARR_STORE_EDITION__,
    requests: !__CONSTELLARR_STORE_EDITION__,
    downloads: !__CONSTELLARR_STORE_EDITION__,
  },
};
