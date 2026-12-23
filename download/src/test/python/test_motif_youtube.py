import importlib.util
import json
import sys
import types
import unittest
from pathlib import Path
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[4]
SOURCE = ROOT / "download/src/main/python/motif_youtube.py"


def load_module():
    ytdlp = types.ModuleType("yt_dlp")
    cookies = types.ModuleType("yt_dlp.cookies")
    extractor = types.ModuleType("yt_dlp.extractor")
    youtube = types.ModuleType("yt_dlp.extractor.youtube")
    utils = types.ModuleType("yt_dlp.utils")

    class YoutubeDL:
        pass

    class YoutubeDLCookieJar:
        pass

    class YoutubeDLError(Exception):
        pass

    class Extractor:
        @classmethod
        def ie_key(cls):
            return cls.__name__

    ytdlp.YoutubeDL = YoutubeDL
    cookies.YoutubeDLCookieJar = YoutubeDLCookieJar
    youtube.YoutubeIE = type("YoutubeIE", (Extractor,), {})
    youtube.YoutubeSearchIE = type("YoutubeSearchIE", (Extractor,), {})
    youtube.YoutubeTabIE = type("YoutubeTabIE", (Extractor,), {})
    utils.YoutubeDLError = YoutubeDLError
    with patch.dict(sys.modules, {
        "yt_dlp": ytdlp,
        "yt_dlp.cookies": cookies,
        "yt_dlp.extractor": extractor,
        "yt_dlp.extractor.youtube": youtube,
        "yt_dlp.utils": utils,
    }):
        spec = importlib.util.spec_from_file_location("motif_youtube_under_test", SOURCE)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
    module._test_error = YoutubeDLError
    return module


motif = load_module()


class Client:
    def __init__(self, result=None, error=None):
        self.result = result
        self.error = error
        self.params = {"http_headers": {"User-Agent": "safe-agent"}}
        self.calls = []
        self.entered = False
        self.exited = False

    def __enter__(self):
        self.entered = True
        return self

    def __exit__(self, *_):
        self.exited = True
        return False

    def add_info_extractor(self, _extractor):
        pass

    def extract_info(self, url, **kwargs):
        self.calls.append((url, kwargs))
        if self.error:
            raise self.error
        return self.result


def entry(video_id, **values):
    return {"id": video_id, "title": f"Song {video_id}", "ie_key": "YoutubeIE", **values}


class YouTubeBridgeTest(unittest.TestCase):
    def call_with_client(self, client, function, *args):
        with patch.object(motif, "_client", return_value=client):
            result = json.loads(function(*args))
        self.assertTrue(client.entered)
        self.assertTrue(client.exited)
        return result

    def test_search_validates_query_deduplicates_and_caps_results(self):
        for query in (" \n", "x" * 161, "bad\x00query"):
            with self.subTest(query=query[:10]):
                self.assertEqual(json.loads(motif.search(query)), {"error": "query"})
        rows = [entry(f"v{i:010d}") for i in range(25)]
        rows[1] = entry("v0000000000", title="Duplicate")
        rows[2] = None
        rows[3] = entry("bad")
        rows[4] = entry("v0000000004", availability="private")
        consumed = []

        def lazy_rows():
            for index, row in enumerate(rows):
                consumed.append(index)
                yield row

        client = Client({"_type": "playlist", "entries": lazy_rows()})
        result = self.call_with_client(client, motif.search, "  song  ")
        self.assertEqual(len(result["tracks"]), 16)
        self.assertEqual(consumed, list(range(20)))
        self.assertEqual(result["tracks"][0]["title"], "Song v0000000000")
        self.assertEqual(client.calls[0][0], "ytsearch20:song")

    def test_playlist_preserves_order_and_counts_skips(self):
        playlist_id = "PL1234567890"
        client = Client({
            "_type": "playlist", "id": playlist_id, "availability": "public",
            "title": "  My   list ", "playlist_count": 5,
            "entries": [entry("abcdefghijk"), None, entry("bad"),
                        entry("private123", availability="private"), entry("lmnopqrstuv")],
        })
        result = self.call_with_client(client, motif.playlist, playlist_id)
        self.assertEqual([track["id"] for track in result["tracks"]], ["abcdefghijk", "lmnopqrstuv"])
        self.assertEqual(result["title"], "My list")
        self.assertEqual(result["skipped"], 3)

    def test_playlist_rejects_reported_or_iterated_over_limit(self):
        playlist_id = "PL1234567890"
        consumed = []

        def never_materialized():
            consumed.append(True)
            yield None

        result = {"_type": "playlist", "id": playlist_id, "availability": "public",
                  "playlist_count": 501, "entries": never_materialized()}
        self.assertEqual(self.call_with_client(Client(result), motif.playlist, playlist_id), {"error": "limit"})
        self.assertEqual(consumed, [])

        class TooMany:
            def __iter__(self):
                for _ in range(1001):
                    consumed.append(True)
                    yield None

        result["playlist_count"] = 0
        result["entries"] = TooMany()
        self.assertEqual(self.call_with_client(Client(result), motif.playlist, playlist_id), {"error": "limit"})
        self.assertEqual(len(consumed), 501)
        self.assertEqual(json.loads(motif.playlist("invalid")), {"error": "unavailable"})

    def test_resolve_selects_only_supported_https_audio(self):
        video_id = "abcdefghijk"
        good = {
            "protocol": "https", "vcodec": "none", "acodec": "opus",
            "url": "https://rr1.googlevideo.com/videoplayback?sig=x", "http_headers": {"User-Agent": "audio-agent"},
        }
        rejected = [
            {**good, "protocol": "http"}, {**good, "vcodec": "avc1"},
            {**good, "manifest_url": "https://example.test/manifest"},
            {**good, "fragments": [{}]}, {**good, "has_drm": True},
            {**good, "is_live": True}, {**good, "url": "https://evil.test/audio"},
        ]
        client = Client({"id": video_id, "live_status": "not_live", "formats": rejected + [good]})
        result = self.call_with_client(client, motif.resolve, video_id)
        self.assertEqual(result["url"], good["url"])
        self.assertEqual(result["userAgent"], "audio-agent")
        client = Client({"id": video_id, "live_status": "not_live", "formats": rejected})
        self.assertEqual(self.call_with_client(client, motif.resolve, video_id), {"error": "audio"})
        self.assertEqual(json.loads(motif.resolve("bad")), {"error": "unavailable"})

    def test_errors_are_sanitized_to_fixed_codes(self):
        cases = ((motif._test_error("HTTP Error 429: https://private.test"), "rate"),
                 (OSError("https://secret.test timed out"), "network"),
                 (motif._test_error("Requested format unavailable at https://private.test"), "audio"),
                 (motif._test_error("token=secret https://private.test"), "unavailable"))
        for error, code in cases:
            with self.subTest(code=code):
                response = self.call_with_client(Client(error=error), motif.search, "song")
                self.assertEqual(response, {"error": code})
                self.assertNotIn("secret", json.dumps(response))
                self.assertNotIn("private.test", json.dumps(response))


if __name__ == "__main__":
    unittest.main()
