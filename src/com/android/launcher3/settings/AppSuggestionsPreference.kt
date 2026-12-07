/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.android.launcher3.ConstantItem
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.settingslib.spa.widget.preference.SwitchPreference
import com.android.settingslib.spa.widget.preference.SwitchPreferenceModel

@Composable
internal fun AppSuggestionsPreference(setting: ConstantItem<Boolean>) {
    val context = LocalContext.current
    val prefs = LauncherPrefs.get(context)
    var enabled by remember(prefs, setting) { mutableStateOf(prefs.get(setting)) }

    SwitchPreference(
        model = object : SwitchPreferenceModel {
            override val title = context.getString(R.string.show_app_suggestions)
            override val checked = { enabled }
            override val onCheckedChange = { value: Boolean ->
                enabled = value
                prefs.put(setting, value)
            }
        },
    )
}
