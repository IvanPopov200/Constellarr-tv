package app.constellarr.tv.player

data class PlayerTrack(
    val id: String,
    val label: String,
    val language: String,
    val selected: Boolean,
)

data class PlayerTracks(
    val audio: List<PlayerTrack> = emptyList(),
    val subtitles: List<PlayerTrack> = emptyList(),
)

data class ExternalSubtitle(
    val uri: String,
    val label: String,
)

enum class PlaybackFit {
    Contain,
    Cover,
}

interface PlaybackEngineHandle {
    fun seek(seconds: Double)
    fun play()
    fun pause()
    fun selectAudioTrack(trackId: String)
    fun selectSubtitleTrack(trackId: String?)
    fun setSubtitleDelay(milliseconds: Int): Boolean
    fun setRate(rate: Float)
    fun setFit(fit: PlaybackFit)
    fun release()
}

data class EngineCallbacks(
    val onDuration: (Double) -> Unit = {},
    val onProgress: (Double) -> Unit = {},
    val onTracks: (PlayerTracks) -> Unit = {},
    val onPlayingChanged: (Boolean) -> Unit = {},
    val onBufferingChanged: (Boolean) -> Unit = {},
    val onEnded: () -> Unit = {},
    val onError: (String) -> Unit = {},
)
