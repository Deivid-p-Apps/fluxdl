package com.deividpapps.fluxdl.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.TorrentWaitReason
import com.deividpapps.fluxdl.data.formatSeedRatioCapX100

/** Rótulo curto da espera de torrent (fila/teto de seed). */
fun torrentWaitLabelRes(reason: TorrentWaitReason): Int = when (reason) {
    TorrentWaitReason.QUEUE -> R.string.torrent_wait_queue
    TorrentWaitReason.SEED_RATIO -> R.string.torrent_wait_seed_ratio
    TorrentWaitReason.SEED_TIME -> R.string.torrent_wait_seed_time
}

/** Explicação da espera com o teto atual (card/detalhe). */
@Composable
fun torrentWaitDescription(
    reason: TorrentWaitReason,
    settings: AppSettings
): String = when (reason) {
    TorrentWaitReason.QUEUE -> stringResource(
        R.string.torrent_wait_queue_desc,
        settings.torrentMaxActiveDownloads
    )
    TorrentWaitReason.SEED_RATIO -> stringResource(
        R.string.torrent_wait_seed_ratio_desc,
        formatSeedRatioCapX100(settings.torrentSeedRatioCapX100)
    )
    TorrentWaitReason.SEED_TIME -> stringResource(
        R.string.torrent_wait_seed_time_desc,
        settings.torrentSeedTimeCapMinutes
    )
}
