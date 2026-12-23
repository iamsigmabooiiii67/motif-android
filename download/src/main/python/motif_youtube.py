"""Anonymous song search, playlist metadata and on-demand audio selection for Motif."""

from __future__ import annotations

import json
import logging
import os
import re
import time
from http.cookiejar import Cookie
from itertools import islice
from typing import Any
from unicodedata import category

from yt_dlp import YoutubeDL
from yt_dlp.cookies import YoutubeDLCookieJar
from yt_dlp.extractor.youtube import YoutubeIE, YoutubeSearchIE, YoutubeTabIE
from yt_dlp.utils import YoutubeDLError

os.environ["YTDLP_NO_PLUGINS"] = "1"
_LOG = logging.Logger("motif_youtube")
_LOG.disabled = True
_LIMIT = 500
_SEARCH_LIMIT = 20
_MAX_SECONDS = 365 * 24 * 60 * 60
_PLAYLIST_ID = re.compile(r"(?:PL|EC|OLAK5uy_)[A-Za-z0-9_-]{10,64}")
_VIDEO_ID = re.compile(r"[A-Za-z0-9_-]{11}")
_MEDIA_URL = re.compile(
    r"https://(?:[a-z0-9-]+\.)*googlevideo\.com(?::443)?/videoplayback\?[^\s\\#]+", re.I | re.ASCII
)
_UNAVAILABLE = {"private video", "deleted video", "video unavailable", "unavailable video", "removed video"}


class _EmptyJar(YoutubeDLCookieJar):
    def set_cookie(self, cookie: Cookie) -> None:
        # Discard both extractor preferences and cookies from HTTP responses.
        return


def _client() -> YoutubeDL:
    client = YoutubeDL({
        "logger": _LOG,
        "quiet": True,
        "no_warnings": True,
        "cachedir": False,
        "proxy": "",
        "geo_bypass": False,
        "js_runtimes": {},
        "remote_components": [],
        "socket_timeout": 10,
        "retries": 1,
        "extractor_retries": 1,
        "simulate": True,
        "skip_download": True,
        "check_formats": False,
        "extract_flat": True,
        # An explicit single format avoids the default FFmpeg merger probe.
        "format": "bestaudio[protocol=https]",
        "compat_opts": ["no-youtube-unavailable-videos", "no-youtube-channel-redirect"],
        "extractor_args": {"youtube": {"player_skip": ["js"], "skip": ["dash", "hls", "translated_subs"]}},
    }, auto_init=False)
    client.cookiejar = _EmptyJar()
    client.add_info_extractor(YoutubeTabIE())
    client.add_info_extractor(YoutubeIE())
    return client


def _failure(error: Exception) -> str:
    # Extractor exceptions may contain URLs. Only fixed codes cross the bridge.
    text = str(error).lower()
    if "http error 429" in text or "too many requests" in text:
        code = "rate"
    elif isinstance(error, OSError) or any(part in text for part in (
        "timed out", "connection", "network", "name resolution", "getaddrinfo", "certificate verify failed",
    )):
        code = "network"
    elif "requested format" in text or "no video formats" in text or "drm protected" in text:
        code = "audio"
    else:
        code = "unavailable"
    return json.dumps({"error": code})


def _available(info: dict[str, Any]) -> bool:
    # Flat entries and some anonymous video responses omit the visibility badge.
    return (
        info.get("availability") in (None, "public")
        and info.get("live_status") in (None, "not_live", "was_live")
        and not info.get("is_live") and not info.get("age_limit")
        and not info.get("has_drm") and not info.get("_has_drm")
    )


def _text(value: str | None) -> str:
    return " ".join((value or "").replace("\x00", "").split())[:256]


def _track(entry: dict[str, Any] | None) -> dict[str, Any] | None:
    if not entry or entry.get("ie_key") != YoutubeIE.ie_key() or not _available(entry):
        return None
    video_id = entry.get("id") or ""
    title = _text(entry.get("title"))
    if not _VIDEO_ID.fullmatch(video_id) or not title or title.strip("[]").casefold() in _UNAVAILABLE:
        return None
    artist = entry.get("artist") or entry.get("channel") or entry.get("uploader")
    seconds = entry.get("duration")
    if not isinstance(seconds, (int, float)) or not 0 < seconds <= _MAX_SECONDS:
        seconds = 0
    return {
        "id": video_id,
        "title": title,
        "artist": _text(artist),
        "durationMs": round(seconds * 1000),
    }


def search(query: str) -> str:
    """Treat the entire input as search text and return only flat video metadata."""
    if not 1 <= len(query) <= 160 or not query.strip() or any(
        category(ch) in {"Cc", "Cs", "Zl", "Zp"} for ch in query
    ):
        return json.dumps({"error": "query"})
    try:
        with _client() as client:
            client.add_info_extractor(YoutubeSearchIE())
            info = client.extract_info(
                f"ytsearch{_SEARCH_LIMIT}:{query.strip()}",
                download=False, process=False, ie_key=YoutubeSearchIE.ie_key(),
            )
            if not info or info.get("_type") != "playlist" or info.get("entries") is None:
                return json.dumps({"error": "unavailable"})
            tracks = {}
            for entry in islice(info["entries"], _SEARCH_LIMIT):
                if track := _track(entry):
                    tracks.setdefault(track["id"], track)
            return json.dumps({"tracks": list(tracks.values())})
    except (YoutubeDLError, OSError) as error:
        return _failure(error)


def playlist(playlist_id: str) -> str:
    """Read only the public playlist, stopping before an oversized list is materialized."""
    if not _PLAYLIST_ID.fullmatch(playlist_id):
        return json.dumps({"error": "unavailable"})
    try:
        with _client() as client:
            info = client.extract_info(
                f"https://www.youtube.com/playlist?list={playlist_id}",
                download=False, process=False, ie_key=YoutubeTabIE.ie_key(),
            )
            if (
                not info or info.get("_type") != "playlist" or info.get("id") != playlist_id
                or info.get("availability") != "public"
            ):
                return json.dumps({"error": "unavailable"})
            reported = info.get("playlist_count") or 0
            if reported > _LIMIT:
                return json.dumps({"error": "limit"})
            tracks = []
            total = 0
            for total, entry in enumerate(info.get("entries") or (), 1):
                if total > _LIMIT:
                    return json.dumps({"error": "limit"})
                if track := _track(entry):
                    tracks.append(track)
            return json.dumps({
                "id": playlist_id,
                "title": _text(info.get("title")),
                "tracks": tracks,
                "skipped": max(total, reported) - len(tracks),
            })
    except (YoutubeDLError, OSError) as error:
        return _failure(error)


def resolve(video_id: str) -> str:
    """Select one ready-to-play audio URL without probing or downloading media."""
    if not _VIDEO_ID.fullmatch(video_id):
        return json.dumps({"error": "unavailable"})
    try:
        with _client() as client:
            info = client.extract_info(
                f"https://www.youtube.com/watch?v={video_id}", download=False, ie_key=YoutubeIE.ie_key(),
            )
            if (
                not info or info.get("_type", "video") != "video" or info.get("id") != video_id
                or not _available(info) or info.get("live_status") not in ("not_live", "was_live")
            ):
                return json.dumps({"error": "unavailable"})
            # yt-dlp orders formats from worst to best, including language preference.
            for fmt in reversed(info.get("formats") or []):
                url = fmt.get("url") or ""
                if (
                    fmt.get("protocol") != "https" or fmt.get("vcodec") != "none"
                    or fmt.get("acodec") in (None, "", "none", "unknown") or fmt.get("has_drm")
                    or fmt.get("manifest_url") or fmt.get("fragments") or fmt.get("is_live")
                    or (fmt.get("available_at") or 0) > time.time() or not _MEDIA_URL.fullmatch(url)
                ):
                    continue
                agent = (fmt.get("http_headers") or {}).get("User-Agent") or client.params["http_headers"]["User-Agent"]
                return json.dumps({"id": video_id, "url": url, "userAgent": agent})
            return json.dumps({"error": "audio"})
    except (YoutubeDLError, OSError) as error:
        return _failure(error)
