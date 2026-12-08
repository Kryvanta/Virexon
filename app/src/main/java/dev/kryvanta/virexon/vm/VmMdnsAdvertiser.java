// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;

/**
 * Advertises the active Windows VM Laptop Mode Hub via mDNS / DNS-SD so LAN browsers can
 * discover Virexon without typing raw IP addresses.
 */
public final class VmMdnsAdvertiser {
    private static final String TAG = "Virexon/mDNS";
    private final NsdManager nsd;
    private NsdManager.RegistrationListener listener;

    public VmMdnsAdvertiser(Context context) {
        this.nsd = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
    }

    public synchronized void start(int port) {
        if (nsd == null || port <= 0) return;
        stop();
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Virexon");
        info.setServiceType("_http._tcp.");
        info.setPort(port);

        NsdManager.RegistrationListener reg = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                Log.i(TAG, "mDNS registered " + serviceInfo.getServiceName() + " :" + port);
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                Log.d(TAG, "mDNS registration failed: " + errorCode);
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo serviceInfo) {}

            @Override
            public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {}
        };
        listener = reg;
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg);
        } catch (Throwable t) {
            listener = null;
            Log.d(TAG, "Could not start mDNS advertisement", t);
        }
    }

    public synchronized void stop() {
        NsdManager.RegistrationListener reg = listener;
        if (reg == null) return;
        listener = null;
        if (nsd == null) return;
        try {
            nsd.unregisterService(reg);
        } catch (Throwable ignored) {}
    }
}
