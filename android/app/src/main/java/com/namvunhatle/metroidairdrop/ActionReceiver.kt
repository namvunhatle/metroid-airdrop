package com.namvunhatle.metroidairdrop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Engine.init(c)
        when (i.action) {
            ACCEPT -> Engine.answer(true)
            DECLINE -> Engine.answer(false)
            OFF -> Engine.turnOff()
        }
    }

    companion object {
        const val ACCEPT = "com.namvunhatle.metroidairdrop.ACCEPT"
        const val DECLINE = "com.namvunhatle.metroidairdrop.DECLINE"
        const val OFF = "com.namvunhatle.metroidairdrop.OFF"
    }
}
