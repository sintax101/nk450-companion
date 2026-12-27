// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nk450.companion.ride.AutoStart

class TestBikeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = AutoStart.start(context)
}
