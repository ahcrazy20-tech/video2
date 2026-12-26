package com.ahcrazy.video2.ui.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.ahcrazy.video2.core.util.TrackLabels

/** One audio or subtitle track inside the video file, as the track picker lists it. */
internal data class TrackOption(val group: TrackGroup, val index: Int, val label: String, val selected: Boolean)

/** The playable audio tracks of the file (a film with several languages lists each one). */
internal fun audioTrackOptions(tracks: Tracks, ar: Boolean): List<TrackOption> = trackOptions(tracks, C.TRACK_TYPE_AUDIO, ar)

/** The subtitle tracks stored inside the file. */
internal fun textTrackOptions(tracks: Tracks, ar: Boolean): List<TrackOption> = trackOptions(tracks, C.TRACK_TYPE_TEXT, ar)

private fun trackOptions(tracks: Tracks, type: Int, ar: Boolean): List<TrackOption> {
    val out = mutableListOf<TrackOption>()
    for (group in tracks.groups) {
        if (group.type != type) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val channels = if (type == C.TRACK_TYPE_AUDIO) format.channelCount else -1
            out += TrackOption(group.mediaTrackGroup, i, TrackLabels.label(format.language, format.label, channels, ar, out.size + 1),
                group.isTrackSelected(i))
        }
    }
    return out
}

/** Plays [option] instead of the file's other track of the same kind. */
internal fun Player.chooseTrack(option: TrackOption) {
    val type = option.group.type
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(type, false)
        .setOverrideForType(TrackSelectionOverride(option.group, option.index))
        .build()
}

/** Turns the file's own subtitles off. */
internal fun Player.hideTextTracks() {
    trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
}
