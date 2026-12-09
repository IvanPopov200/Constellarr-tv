import { describe, expect, it } from "vitest";
import {
  normalizePairingCode,
  normalizeServerUrl,
  parsePairingLink,
  parsePastedToken,
  sendsInTheClear,
} from "./urlSafety";

function expectOk<T>(res: { ok: true; value: T } | { ok: false; error: string }): T {
  expect(res.ok).toBe(true);
  if (!res.ok) throw new Error(res.error);
  return res.value;
}

describe("UrlSafety (parity with UrlSafetyTest.kt)", () => {
  it("keeps host and base path and trims trailing slashes", () => {
    expect(expectOk(normalizeServerUrl(" HTTP://192.168.1.10:8080/constellarr// "))).toBe(
      "http://192.168.1.10:8080/constellarr",
    );
    expect(expectOk(normalizeServerUrl("https://NAS.Example.com/Media"))).toBe(
      "https://nas.example.com/Media",
    );
    expect(expectOk(normalizeServerUrl("http://[FD12::1]:8080"))).toBe("http://[fd12::1]:8080");
  });

  it("decodes unreserved escapes and uppercases remaining escapes", () => {
    expect(expectOk(normalizeServerUrl("http://nas/Media%20Archive"))).toBe(
      "http://nas/Media%20Archive",
    );
    expect(expectOk(normalizeServerUrl("http://nas/media%2Earchive"))).toBe(
      "http://nas/media.archive",
    );
    expect(expectOk(normalizeServerUrl("http://nas/caf%c3%a9/media"))).toBe(
      "http://nas/caf%C3%A9/media",
    );
    expect(expectOk(normalizeServerUrl('http://nas/café/"x"'))).toBe(
      "http://nas/caf%C3%A9/%22x%22",
    );
    expect(expectOk(normalizeServerUrl("http://nas/a.b/..c"))).toBe("http://nas/a.b/..c");
    expect(expectOk(normalizeServerUrl("http://nas/%41%7e%2d%5F%30"))).toBe("http://nas/A~-_0");
    expect(expectOk(normalizeServerUrl("http://nas/media%3barchive"))).toBe(
      "http://nas/media%3Barchive",
    );
    expect(expectOk(normalizeServerUrl("http://nas/media;archive"))).toBe(
      "http://nas/media;archive",
    );
    expect(expectOk(normalizeServerUrl("http://nas/a%40b%25c%3A%2b"))).toBe(
      "http://nas/a%40b%25c%3A%2B",
    );
    expect(expectOk(normalizeServerUrl("http://nas/[x]^`{|}"))).toBe(
      "http://nas/%5Bx%5D%5E%60%7B%7C%7D",
    );
  });

  it("rejects zone ids, dot segments, credentials, and malformed urls", () => {
    const rejected = [
      "",
      "192.168.1.10:8080",
      "ftp://nas",
      "http://user:pw@nas",
      "http://nas/?x=1",
      "http://nas/#top",
      "http://ex\u0430mple.com", // Cyrillic a
      "http://nas server",
      "http://10.0.0.1%2e.attacker.example",
      "http://nas%2fx",
      "http://[fe80::1%en0]",
      "http://[FE80::1%25en0]:8080/",
      "http://[1:2:3]",
      "http://[::1::2]",
      "http://nas:0",
      "http://nas:70000",
      "http://nas\\@evil.example",
      "http://nas/Media/%2e%2e",
      "http://nas/Media/.%2E",
      "http://nas/Media/..",
      "http://nas/old/../media",
      "http://nas/./Media",
      "http://nas/a//b",
      "http://nas/a%2Fb",
      "http://nas/a%5cb",
      "http://nas/a%00",
      "http://nas/a%1F",
      "http://nas/a%7f",
      "http://nas/a%zz",
      "http://nas/a%",
      "http://nas/a%FF",
      "http://nas/a\u0001b",
      "http://nas/a\\b",
      "http://nas/\ud800",
    ];
    for (const input of rejected) {
      expect(normalizeServerUrl(input).ok, `Expected rejection for: ${input}`).toBe(false);
    }
  });

  it("allows https and private LAN, Tailscale, IPv6, and single-label hosts", () => {
    const safe = [
      "https://media.example.com",
      "HTTPS://8.8.8.8/constellarr",
      "http://10.0.0.5:8080",
      "http://172.16.0.1",
      "http://172.31.255.255",
      "http://192.168.1.10:8080/constellarr",
      "http://127.0.0.1:8080",
      "http://100.64.0.1",
      "http://100.127.255.255",
      "http://[::1]:8080",
      "http://[0:0:0:0:0:0:0:1]",
      "http://[0000::0001]",
      "http://[fd12:3456::1]",
      "http://[fc00::1]",
      "http://[fe80::1]",
      "http://[febf::1]",
      "http://[::ffff:192.168.1.10]",
      "http://[::ffff:c0a8:10a]",
      "http://[::FFFF:0A00:0001]:8080",
      "http://localhost:8080",
      "http://app.localhost:8080",
      "http://nas.local:8080",
      "http://nas.local.",
      "http://nas.tailnet-1234.ts.net",
      "http://jellyfin:8096",
      "http://nas:8080",
      "http://192.168.1.10:8080/api/v1/stream/7?token=x",
    ];
    for (const url of safe) {
      expect(sendsInTheClear(url), `Expected safe for: ${url}`).toBe(false);
    }
  });

  it("flags public or unparseable http URLs as cleartext", () => {
    const cleartext = [
      "http://media.example.com",
      "http://8.8.8.8",
      "HTTP://8.8.8.8",
      "http://172.15.0.1",
      "http://172.32.0.1",
      "http://100.63.255.255",
      "http://100.128.0.1",
      "http://192.169.1.1",
      "http://010.0.0.1",
      "http://167772161",
      "http://0x7f000001",
      "http://[2001:db8::1]",
      "http://[fc::1]",
      "http://[fec0::1]",
      "http://[::ffff:8.8.8.8]",
      "http://[::ffff:808:808]",
      "http://[::2]",
      "http://nas.local.example.com",
      "http://ts.net.example.com",
      "http://10.0.0.1%2e.attacker.example",
      "http://192.168.1.1%25.attacker.example",
      "http://[2001:db8::1%25.local]",
      "http://[fe80::1%25en0]:8080",
      "http://nas\\@evil.example",
      "http://media.example.com/api/v1/stream/7?token=x",
    ];
    for (const url of cleartext) {
      expect(sendsInTheClear(url), `Expected cleartext warning for: ${url}`).toBe(true);
    }
  });

  it("normalizes pairing codes, pasted tokens, and pairing links", () => {
    expect(normalizePairingCode(" abcd-ef23 45 ")).toBe("ABCDEF2345");

    expect(expectOk(parsePastedToken(" ctlr_abc ", "http://nas:8080/"))).toEqual({
      serverUrl: "http://nas:8080",
      token: "ctlr_abc",
      minted: false,
    });
    expect(
      expectOk(
        parsePastedToken(
          '{"version":1,"serverURL":"HTTP://nas:8080/","token":"ctlr_abc"}',
          "http://nas:8080",
        ),
      ),
    ).toEqual({
      serverUrl: "http://nas:8080",
      token: "ctlr_abc",
      minted: false,
    });

    const mismatch = parsePastedToken(
      '{"version":1,"serverURL":"https://elsewhere.example","token":"ctlr_abc"}',
      "http://nas:8080",
    );
    expect(mismatch.ok).toBe(false);
    if (!mismatch.ok) {
      expect(mismatch.error).toContain("https://elsewhere.example");
    }

    expect(parsePairingLink(null, null)).toBeNull();
    expect(expectOk(parsePairingLink("https://NAS.example.com/", "abcd-ef23")!)).toEqual({
      serverUrl: "https://nas.example.com",
      code: "ABCDEF23",
    });
    expect(parsePairingLink("http://nas", " - ")?.ok).toBe(false);
    expect(parsePairingLink("nas", "ABCD")?.ok).toBe(false);
  });
});
