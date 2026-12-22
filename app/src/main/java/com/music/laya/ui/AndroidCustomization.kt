package com.music.laya.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

@Composable
internal fun androidText(ko: String, en: String): String =
    if (LocalConfiguration.current.locales[0].language == "ko") ko else en
