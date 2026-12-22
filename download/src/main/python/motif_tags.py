"""Audio container checks and in-place metadata for the queue's local copies."""

from base64 import b64decode, b64encode
from binascii import Error as Base64Error
from collections.abc import Buffer
from pathlib import Path

from mutagen import File, FileType, MutagenError
from mutagen.aac import AAC
from mutagen.flac import FLAC, Picture
from mutagen.id3 import APIC, ID3, TALB, TIT2, TPE1, Encoding, ID3NoHeaderError, PictureType
from mutagen.mp3 import MP3
from mutagen.mp4 import MP4, MP4Cover
from mutagen.oggflac import OggFLAC
from mutagen.oggopus import OggOpus
from mutagen.oggvorbis import OggVorbis
from mutagen.wave import WAVE

_READERS = {".aac": AAC, ".flac": FLAC, ".m4a": MP4, ".mp3": MP3, ".opus": OggOpus, ".wav": WAVE}
EXTENSIONS = frozenset(_READERS) | {".ogg"}


def open_audio(path: Path) -> FileType:
    """Parse the requested format, without falling back to a tag-only parser."""
    extension = path.suffix.lower()
    if extension == ".ogg":
        audio = File(path, options=(OggVorbis, OggOpus, OggFLAC))
    else:
        audio = _READERS[extension](path)
    if audio is None or audio.info.channels <= 0:
        raise MutagenError("No audio track")
    if isinstance(audio, MP4) and audio.info.codec.partition(".")[0] not in {
        "mp4a", "alac", "ac-3", "ec-3", "Opus", "fLaC",
    }:
        raise MutagenError("Unsupported or protected audio track")
    return audio


def _write_id3(tags: ID3, fields: list[str], art: Picture | None) -> None:
    for frame, value in zip((TIT2, TPE1, TALB), fields, strict=True):
        if value:
            tags.add(frame(encoding=Encoding.UTF8, text=[value]))
    if art is None:
        return
    front = APIC(encoding=Encoding.UTF8, mime=art.mime, type=art.type, desc="Cover", data=art.data)
    others = [image for image in tags.getall("APIC") if image.type != art.type]
    # APIC keys depend on description, even for pictures with different roles.
    while any(image.HashKey == front.HashKey for image in others):
        front.salt += " "
    tags.setall("APIC", [front, *others])


def _front_picture(value: str) -> bool:
    # The first four bytes of a FLAC picture block are its big-endian picture type.
    try:
        return b64decode(value[:8], validate=True)[:4] == b"\x00\x00\x00\x03"
    except (ValueError, Base64Error):
        return False


def _write_art(audio: FileType, art: Picture) -> None:
    if isinstance(audio, MP4):
        fmt = MP4Cover.FORMAT_PNG if art.mime == "image/png" else MP4Cover.FORMAT_JPEG
        audio["covr"] = [MP4Cover(art.data, imageformat=fmt), *audio.get("covr", [])[1:]]
    elif isinstance(audio, FLAC):
        others = [image for image in audio.pictures if image.type != art.type]
        audio.clear_pictures()
        audio.add_picture(art)
        for image in others:
            audio.add_picture(image)
    else:
        key = "metadata_block_picture"
        others = [value for value in audio.get(key, []) if not _front_picture(value)]
        audio[key] = [b64encode(art.write()).decode("ascii"), *others]


def tag(
    filename: str,
    title: str,
    artist: str,
    album: str,
    cover: Buffer | None,
    mime: str | None,
    width: int,
    height: int,
) -> None:
    """Keep existing fields and artwork when the caller supplies no replacement."""
    fields = [value.replace("\x00", "").strip() for value in (title, artist, album)]
    if not any(fields) and cover is None:
        return
    audio = open_audio(Path(filename))
    art = None
    if cover is not None:
        if mime not in ("image/jpeg", "image/png"):
            raise ValueError("Unsupported cover type")
        art = Picture()
        art.type = PictureType.COVER_FRONT
        art.mime, art.width, art.height = mime, width, height
        art.data = bytes(cover)

    if isinstance(audio, AAC):
        # Mutagen reads ADTS streams but delegates their tags to standalone ID3.
        try:
            tags = ID3(filename)
        except ID3NoHeaderError:
            tags = ID3()
        _write_id3(tags, fields, art)
        tags.save(filename)
        return

    if audio.tags is None:
        audio.add_tags()
    if isinstance(audio.tags, ID3):
        _write_id3(audio.tags, fields, art)
    else:
        keys = ("©nam", "©ART", "©alb") if isinstance(audio, MP4) else ("title", "artist", "album")
        for key, value in zip(keys, fields, strict=True):
            if value:
                audio[key] = [value]
        if art is not None:
            _write_art(audio, art)
    audio.save()
