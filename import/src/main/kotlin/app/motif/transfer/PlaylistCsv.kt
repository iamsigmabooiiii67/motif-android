package app.motif.transfer

import app.motif.library.Entry

internal fun parseCsv(text: String, filename: String, source: String): List<IncomingPlaylist> {
    val firstLine = text.lineSequence().first()
    val declared = firstLine.takeIf { it.length == 5 && it.startsWith("sep=", true) }?.last()
    val delimiter = declared ?: listOf(',', ';', '\t').maxBy { delimiterCount(firstLine, it) }
    val rows = csvRows(text, delimiter).drop(if (declared == null) 0 else 1).iterator()
    require(rows.hasNext()) { "The CSV is empty." }
    val first = rows.next()
    val headers = first.map { cell -> cell.lowercase().filter(Char::isLetterOrDigit) }
    fun column(vararg names: String): Int = names.firstNotNullOfOrNull { name ->
        headers.indexOf(name).takeIf { it >= 0 }
    } ?: -1

    val titleColumn = column("trackname", "tracktitle", "songname", "songtitle", "title", "name", "track", "song")
    val header = titleColumn >= 0
    require(header || first.size >= 2) { "The CSV needs a title column or artist and title pairs." }
    val title = if (header) titleColumn else 1
    val artist = if (header) column("artistnames", "artistname", "artists", "artist", "trackartists", "trackartist", "performer") else 0
    val album = if (header) column("albumname", "album", "record") else 2
    val ms = column("durationms", "durationmilliseconds", "lengthms", "trackdurationms", "timems")
    val seconds = column("durationseconds", "durationsec", "durations", "lengthseconds", "lengths")
    val time = when {
        !header -> 3
        ms >= 0 -> ms
        seconds >= 0 -> seconds
        else -> column("duration", "length", "time", "trackduration")
    }
    val isrc = if (header) column("isrc", "isrccode", "trackisrc") else 4
    val url = column("trackurl", "trackuri", "spotifytrackuri", "spotifyuri", "spotifyurl", "url", "link", "uri")
    val artwork = column("artwork", "artworkurl", "coverurl", "albumimageurl", "albumcoverurl")
    val playlist = column("playlistname", "playlist")
    val groups = linkedMapOf<String, MutableList<Entry>>()
    fun addRow(row: List<String>) {
        fun field(index: Int) = row.getOrNull(index).orEmpty()
        val song = field(title).ifBlank { return }
        val name = field(playlist).ifBlank { filename }
        groups.getOrPut(name) { mutableListOf() } += Entry(
            title = song,
            artist = field(artist),
            album = field(album),
            durationMs = duration(field(time), ms >= 0, seconds >= 0),
            isrc = field(isrc).ifBlank { null },
            artwork = externalLink(field(artwork)),
            link = externalLink(field(url)),
        )
    }
    if (!header) addRow(first)
    for (row in rows) addRow(row)
    return groups.map { (name, tracks) ->
        IncomingPlaylist(name, if (playlist >= 0) "$source:${sourceToken(name)}" else source, tracks)
    }
}

private fun delimiterCount(line: String, delimiter: Char): Int {
    var quoted = false
    return line.count {
        if (it == '"') quoted = !quoted
        !quoted && it == delimiter
    }
}

// Walk records, not lines: a quoted title can contain both a newline and the delimiter.
private fun csvRows(input: String, delimiter: Char) = sequence {
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    while (i < input.length) {
        val ch = input[i++]
        when {
            quoted && ch == '"' && input.getOrNull(i) == '"' -> {
                cell.append('"')
                i++
            }
            ch == '"' && (quoted || cell.isBlank()) -> quoted = !quoted
            quoted -> cell.append(ch)
            ch == delimiter -> {
                row.add(cell.toString().trim())
                cell.clear()
            }
            ch == '\r' || ch == '\n' -> {
                if (ch == '\r' && input.getOrNull(i) == '\n') i++
                row.add(cell.toString().trim())
                if (row.any { it.isNotEmpty() }) yield(row)
                row = mutableListOf()
                cell.clear()
            }
            else -> cell.append(ch)
        }
    }
    require(!quoted) { "An opening quote in the CSV has no closing quote." }
    row.add(cell.toString().trim())
    if (row.any { it.isNotEmpty() }) yield(row)
}
