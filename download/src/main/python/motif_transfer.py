"""Use yt-dlp's HTTP file downloader on a single, already authorized URL."""

from __future__ import annotations

import logging
import os
import re
import ssl
from http.client import HTTPException, HTTPResponse
from pathlib import Path
from typing import TYPE_CHECKING
from urllib.parse import unquote, urlsplit
from urllib.request import HTTPSHandler, OpenerDirector, Request

from mutagen import MutagenError
from yt_dlp import YoutubeDL
from yt_dlp.downloader.http import HttpFD
from yt_dlp.networking import Request as DownloadRequest
from yt_dlp.networking import Response
from yt_dlp.networking.exceptions import HTTPError, TransportError

from motif_tags import EXTENSIONS, open_audio

if TYPE_CHECKING:
    from app.motif.download import TransferProgress

# auto_init=False disables extractor registration, but plugin discovery is separate.
os.environ["YTDLP_NO_PLUGINS"] = "1"
_LOG = logging.Logger("motif_transfer")
_LOG.disabled = True
_MAX_BYTES = 512 * 1024 * 1024
_TOO_LARGE = "Choose an audio file of 512 MiB or less."
_INVALID = "Use a direct HTTPS audio file without sign-in details or query parameters."
_NOT_AUDIO = "The server didn't return a complete, unprotected audio file."
_SERVICE = re.compile(
    r"(?:^|[.-])(?:youtube\w*|youtu|ytimg|googlevideo|spotify\w*|spoti|scdn|"
    r"soundcloud\w*|sndcdn|tidal|deezer|dzcdn)(?:[.-]|$)"
)
_MANIFEST = re.compile(r"\.(?:m3u8?|mpd|ism[lc]?|f4m|pls|xspf)(?:[./]|$)", re.I)
_AUDIO_TYPES = {
    "audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/mpeg3", "audio/x-mpeg",
    "audio/flac", "audio/x-flac", "audio/mp4", "audio/m4a", "audio/x-m4a",
    "audio/aac", "audio/x-aac", "audio/aacp", "audio/wav", "audio/wave",
    "audio/x-wav", "audio/vnd.wave", "audio/ogg", "audio/opus", "audio/vorbis",
    "audio/x-vorbis+ogg", "application/ogg", "application/octet-stream",
}


class _Rejected(ValueError):
    """Only fixed, user-facing messages may cross the bridge as download errors."""


def _check_url(url: str, suffix: str) -> None:
    parsed = urlsplit(url)
    host = (parsed.hostname or "").rstrip(".")
    if (
        len(url) > 4096 or not url.isprintable() or not url.lower().startswith("https://")
        or parsed.scheme != "https" or not host or not parsed.netloc.isascii()
        or parsed.username is not None or parsed.password is not None or parsed.port == 0
        or "%" in parsed.netloc or any(ch in url for ch in "\\?#")
        or _SERVICE.search(host) or suffix not in EXTENSIONS
    ):
        raise _Rejected(_INVALID)
    if host == "jamendo.com" or host.endswith(".jamendo.com"):
        if (
            suffix == ".mp3" and host.endswith(".storage.jamendo.com")
            and parsed.port in (None, 443)
            and re.fullmatch(r"/download/track/[0-9]+/mp32/?", parsed.path)
        ):
            return
        raise _Rejected(_INVALID)
    segments = [unquote(segment, errors="strict") for segment in parsed.path.split("/")]
    if any(
        not segment.isprintable() or segment in (".", "..") or any(c in segment for c in "/\\?#;")
        for segment in segments
    ) or _MANIFEST.search("/".join(segments)) or Path(segments[-1]).suffix.lower() != suffix:
        raise _Rejected(_INVALID)


class _DirectDL(YoutubeDL):
    def __init__(self, progress: TransferProgress) -> None:
        super().__init__({
            "quiet": True,
            "noprogress": True,
            "no_warnings": True,
            "logger": _LOG,
            "cachedir": False,
            "js_runtimes": {},
            "continuedl": True,
            "nopart": False,
            "retries": 2,
            "retry_sleep_functions": {"http": lambda n: 0.5 * (n + 1)},
            "max_filesize": _MAX_BYTES,
            "buffersize": 128 * 1024,
            "noresizebuffer": True,
            "progress_delta": 0.25,
        }, auto_init=False)
        self.progress = progress
        self.total = 0
        self.checking_size = 0
        self.validator: str | None = None
        self.body: HTTPResponse | None = None
        # The queue already resolved the final URL. Install no redirect, cookie,
        # auth, proxy, or non-HTTPS handlers, including on retries and range probes.
        self.opener = OpenerDirector()
        self.opener.add_handler(HTTPSHandler(debuglevel=0))

    def close(self) -> None:
        if self.body is not None:
            self.body.close()
        super().close()

    def urlopen(self, request: DownloadRequest) -> Response:
        if self.body is not None:
            self.body.close()
        headers = {
            "User-Agent": "Motif/0.1.0 (https://github.com/iamsigmabooiiii67/motif-android)",
            "Accept-Encoding": "identity",
        }
        offset = 0
        if requested := request.headers.get("Range"):
            match = re.fullmatch(r"bytes=([0-9]+)-", requested)
            if not match:
                raise _Rejected(_NOT_AUDIO)
            offset = int(match[1])
            headers["Range"] = requested
        self.progress.report(offset or self.checking_size, self.total)
        try:
            body = self.opener.open(Request(request.url, headers=headers), timeout=15)
        except (OSError, HTTPException) as error:
            if isinstance(getattr(error, "reason", error), ssl.SSLCertVerificationError):
                raise _Rejected("Couldn't verify the file server's certificate.") from None
            raise TransportError("File server unavailable") from None
        self.body = body
        if body.status == 416 and offset:
            # HttpFD retries without Range to check for an already complete .part.
            self.checking_size = offset
            raise HTTPError(Response(body, request.url, {}, status=416))
        if body.status in (408, 429) or 500 <= body.status < 600:
            raise TransportError("Temporary file server error")
        if 300 <= body.status < 400:
            raise _Rejected("The file link changed. Use the final HTTPS audio link.")
        if body.status not in (200, 206):
            raise _Rejected("The file server refused the download.")
        return self._audio_response(body, offset)

    def _audio_response(self, body: HTTPResponse, offset: int) -> Response:
        length = body.getheader("Content-Length", "")
        mime = body.getheader("Content-Type", "").partition(";")[0].strip().lower()
        if (
            mime not in _AUDIO_TYPES or not re.fullmatch(r"[0-9]{1,12}", length)
            or body.getheader("Content-Encoding", "identity").lower() != "identity"
            or body.getheader("Transfer-Encoding") is not None
            or body.getheader("icy-metaint") is not None
        ):
            raise _Rejected(_NOT_AUDIO)
        start = offset if body.status == 206 else 0
        total = start + int(length)
        if total > _MAX_BYTES:
            raise _Rejected(_TOO_LARGE)
        if total < 32 or not int(length):
            raise _Rejected(_NOT_AUDIO)
        validator = body.getheader("ETag") or body.getheader("Last-Modified")
        response_headers = {"Content-Length": length}
        content_range = body.getheader("Content-Range")
        if body.status == 206:
            if not start or content_range != f"bytes {start}-{total - 1}/{total}":
                raise _Rejected("The server returned an incomplete byte range.")
            if self.total and (total != self.total or validator != self.validator):
                raise _Rejected("The audio file changed during download. Retry the download.")
            response_headers["Content-Range"] = content_range
        elif content_range is not None:
            raise _Rejected(_NOT_AUDIO)
        self.total, self.validator = total, validator
        self.progress.report(total if self.checking_size == total else start, total)
        self.checking_size = 0
        return Response(body, body.url, response_headers, status=body.status)

    def report(self, status: dict) -> None:
        # HttpFD sends 'finished' after renaming. Interrupt on the last write instead.
        if status["status"] == "downloading":
            self.progress.report(status["downloaded_bytes"], self.total)


def fetch(url: str, filename: str, progress: TransferProgress) -> str | None:
    """Return a safe rejection message or None; let IO and Java cancellation propagate."""
    destination = Path(filename)
    part = Path(filename + ".part")
    try:
        _check_url(url, destination.suffix.lower())
        if not destination.is_absolute() or destination.is_symlink() or part.is_symlink():
            raise _Rejected("Invalid temporary audio path.")
        if part.exists() and (not part.is_file() or part.stat().st_size > _MAX_BYTES):
            raise _Rejected("The partial download is invalid. Remove it and try again.")
        if destination.exists():
            if not destination.is_file() or destination.stat().st_size:
                raise _Rejected("The temporary audio path is already in use.")
            destination.unlink()

        with _DirectDL(progress) as ydl:
            downloader = HttpFD(ydl, ydl.params)
            downloader.add_progress_hook(ydl.report)
            success, transferred = downloader.download(filename, {"url": url})
            if not success or not transferred:
                raise _Rejected("Couldn't finish downloading the audio file.")
        try:
            # HttpFD normally accepts a small size difference after HTTP 416.
            if destination.stat().st_size != ydl.total:
                raise _Rejected("The download is incomplete. Retry to get a fresh copy.")
            open_audio(destination)
        except Exception:
            destination.unlink(missing_ok=True)
            raise
    except _Rejected as error:
        return str(error)
    except MutagenError:
        return _NOT_AUDIO
    return None
