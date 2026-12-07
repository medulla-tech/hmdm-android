/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.netfilter;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class NetworkFilterVpnService extends VpnService {

    public static final String ACTION_STOP = "com.hmdm.launcher.netfilter.STOP";
    public static final String EXTRA_FILTER_MODE = "filterMode";
    public static final String EXTRA_BLOCKED_DOMAINS = "blockedDomains";
    public static final String EXTRA_ALLOWED_DOMAINS = "allowedDomains";

    private static final String TAG = "HmdmNetFilter";

    private static final String VPN_ADDRESS = "10.111.222.1";
    private static final String VPN_DNS_SERVER = "10.111.222.2";
    private static final String REAL_DNS_SERVER = "8.8.8.8";
    private static final int DNS_PORT = 53;
    private static final int PREFIX_LENGTH = 32;
    private static final int MTU = 1500;

    private ParcelFileDescriptor vpnInterface;
    private Thread filterThread;
    private volatile boolean running = false;

    private volatile Set<String> blockedDomains = new HashSet<>();
    private volatile Set<String> allowedDomains = new HashSet<>();
    private volatile String filterMode = "BLOCKLIST";

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopVpn();
            return START_NOT_STICKY;
        }

        if (intent != null && intent.hasExtra(EXTRA_FILTER_MODE)) {
            // Started manually with full config in extras
            String mode = intent.getStringExtra(EXTRA_FILTER_MODE);
            if (mode != null) filterMode = mode;
            ArrayList<String> blocked = intent.getStringArrayListExtra(EXTRA_BLOCKED_DOMAINS);
            ArrayList<String> allowed = intent.getStringArrayListExtra(EXTRA_ALLOWED_DOMAINS);
            blockedDomains = blocked != null ? new HashSet<>(blocked) : new HashSet<>();
            allowedDomains = allowed != null ? new HashSet<>(allowed) : new HashSet<>();
        } else {
            // Started by the system (always-on VPN restart) — load config from SharedPreferences
            loadConfigFromPrefs();
        }

        stopVpn();
        startVpn();
        return START_STICKY;
    }

    private void loadConfigFromPrefs() {
        SharedPreferences prefs = getSharedPreferences("netfilter", MODE_PRIVATE);
        filterMode = prefs.getString(EXTRA_FILTER_MODE, "BLOCKLIST");
        try {
            org.json.JSONArray blockedArr = new org.json.JSONArray(prefs.getString("blockedDomainsJson", "[]"));
            org.json.JSONArray allowedArr = new org.json.JSONArray(prefs.getString("allowedDomainsJson", "[]"));
            blockedDomains = new HashSet<>();
            for (int i = 0; i < blockedArr.length(); i++) blockedDomains.add(blockedArr.getString(i));
            allowedDomains = new HashSet<>();
            for (int i = 0; i < allowedArr.length(); i++) allowedDomains.add(allowedArr.getString(i));
        } catch (Exception e) {
            Log.w(TAG, "Failed to load netfilter config from prefs", e);
            blockedDomains = new HashSet<>();
            allowedDomains = new HashSet<>();
        }
        Log.d(TAG, "Loaded netfilter config from prefs: mode=" + filterMode
                + " blocked=" + blockedDomains.size() + " allowed=" + allowedDomains.size());
    }

    @Override
    public void onDestroy() {
        stopVpn();
        super.onDestroy();
    }

    private void startVpn() {
        try {
            Builder builder = new Builder();
            builder.setSession("HMDM NetFilter");
            builder.setMtu(MTU);
            builder.addAddress(VPN_ADDRESS, PREFIX_LENGTH);
            builder.addRoute(VPN_DNS_SERVER, PREFIX_LENGTH);
            builder.addDnsServer(VPN_DNS_SERVER);

            vpnInterface = builder.establish();
            if (vpnInterface == null) {
                Log.e(TAG, "Failed to establish VPN interface");
                return;
            }

            running = true;
            filterThread = new Thread(this::runFilterLoop, "HmdmNetFilter-DNS");
            filterThread.setDaemon(true);
            filterThread.start();
            Log.i(TAG, "NetFilter VPN started (mode=" + filterMode + ", blocked=" + blockedDomains.size()
                    + ", allowed=" + allowedDomains.size() + ")");
        } catch (Exception e) {
            Log.e(TAG, "Error starting VPN", e);
        }
    }

    private void stopVpn() {
        running = false;
        if (filterThread != null) {
            filterThread.interrupt();
            filterThread = null;
        }
        if (vpnInterface != null) {
            try {
                vpnInterface.close();
            } catch (IOException e) {
                Log.w(TAG, "Error closing VPN interface: " + e.getMessage());
            }
            vpnInterface = null;
        }
    }

    private void runFilterLoop() {
        FileInputStream in = new FileInputStream(vpnInterface.getFileDescriptor());
        FileOutputStream out = new FileOutputStream(vpnInterface.getFileDescriptor());
        byte[] packet = new byte[MTU * 2];

        while (running) {
            try {
                int length = in.read(packet);
                if (length <= 0) {
                    Thread.sleep(5);
                    continue;
                }

                if (length < 20) continue;
                int version = (packet[0] >> 4) & 0xF;
                if (version != 4) continue;

                int protocol = packet[9] & 0xFF;
                if (protocol != 17) continue;

                int ipHeaderLen = (packet[0] & 0xF) * 4;
                if (length < ipHeaderLen + 8) continue;

                int dstPort = ((packet[ipHeaderLen + 2] & 0xFF) << 8) | (packet[ipHeaderLen + 3] & 0xFF);
                if (dstPort != DNS_PORT) continue;

                int srcPort = ((packet[ipHeaderLen] & 0xFF) << 8) | (packet[ipHeaderLen + 1] & 0xFF);
                int udpPayloadLen = ((packet[ipHeaderLen + 4] & 0xFF) << 8) | (packet[ipHeaderLen + 5] & 0xFF) - 8;
                int dnsOffset = ipHeaderLen + 8;

                if (udpPayloadLen < 12 || dnsOffset + udpPayloadLen > length) continue;

                byte[] dnsQuery = Arrays.copyOfRange(packet, dnsOffset, dnsOffset + udpPayloadLen);
                String domain = parseDnsQuestionDomain(dnsQuery);

                if (domain == null || domain.isEmpty()) {
                    forwardToRealDns(dnsQuery, packet, ipHeaderLen, srcPort, out);
                    continue;
                }

                Log.d(TAG, "DNS query for: " + domain);

                if (isDomainBlocked(domain)) {
                    Log.i(TAG, "Blocking: " + domain);
                    byte[] nxdomain = buildNxDomain(dnsQuery);
                    byte[] reply = wrapInUdpIp(packet, ipHeaderLen, srcPort, nxdomain);
                    if (reply != null) out.write(reply);
                } else {
                    forwardToRealDns(dnsQuery, packet, ipHeaderLen, srcPort, out);
                }

            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                if (running) Log.e(TAG, "Packet processing error", e);
            }
        }

        try { in.close(); } catch (IOException ignored) {}
        try { out.close(); } catch (IOException ignored) {}
    }

    private boolean isDomainBlocked(String domain) {
        String lower = domain.toLowerCase();
        if ("BLOCKLIST".equals(filterMode)) {
            return matchesSet(lower, blockedDomains);
        } else {
            return !matchesSet(lower, allowedDomains);
        }
    }

    private boolean matchesSet(String domain, Set<String> set) {
        if (set.contains(domain)) return true;
        for (String rule : set) {
            if (rule.startsWith("*.")) {
                String suffix = rule.substring(1);
                if (domain.endsWith(suffix) || domain.equals(suffix.substring(1))) return true;
            } else {
                if (domain.endsWith("." + rule)) return true;
            }
        }
        return false;
    }

    private String parseDnsQuestionDomain(byte[] dns) {
        if (dns.length < 12) return null;
        int qdCount = ((dns[4] & 0xFF) << 8) | (dns[5] & 0xFF);
        if (qdCount == 0) return null;

        int pos = 12;
        StringBuilder sb = new StringBuilder();
        try {
            while (pos < dns.length) {
                int labelLen = dns[pos] & 0xFF;
                if (labelLen == 0) break;
                if ((labelLen & 0xC0) == 0xC0) return null;
                pos++;
                if (pos + labelLen > dns.length) return null;
                if (sb.length() > 0) sb.append('.');
                sb.append(new String(dns, pos, labelLen, "ASCII"));
                pos += labelLen;
            }
        } catch (Exception e) {
            return null;
        }
        return sb.toString();
    }

    private byte[] buildNxDomain(byte[] query) {
        byte[] resp = Arrays.copyOf(query, query.length);
        resp[2] = (byte) 0x81;
        resp[3] = (byte) 0x83;
        resp[6] = 0; resp[7] = 0;
        resp[8] = 0; resp[9] = 0;
        resp[10] = 0; resp[11] = 0;
        return resp;
    }

    private void forwardToRealDns(byte[] dnsQuery, byte[] origPacket, int ipHeaderLen,
                                   int srcPort, FileOutputStream out) {
        try {
            DatagramSocket socket = new DatagramSocket();
            protect(socket);

            InetAddress server = InetAddress.getByName(REAL_DNS_SERVER);
            DatagramPacket query = new DatagramPacket(dnsQuery, dnsQuery.length, server, DNS_PORT);
            socket.setSoTimeout(4000);
            socket.send(query);

            byte[] buf = new byte[4096];
            DatagramPacket response = new DatagramPacket(buf, buf.length);
            socket.receive(response);
            socket.close();

            byte[] dnsResp = Arrays.copyOf(buf, response.getLength());
            byte[] ipReply = wrapInUdpIp(origPacket, ipHeaderLen, srcPort, dnsResp);
            if (ipReply != null) out.write(ipReply);
        } catch (Exception e) {
            Log.d(TAG, "Forward DNS failed: " + e.getMessage());
        }
    }

    private byte[] wrapInUdpIp(byte[] origPacket, int ipHeaderLen, int srcPort, byte[] dnsPayload) {
        int totalLen = 20 + 8 + dnsPayload.length;
        byte[] reply = new byte[totalLen];

        reply[0] = 0x45;
        reply[1] = 0x00;
        reply[2] = (byte) (totalLen >> 8);
        reply[3] = (byte) (totalLen & 0xFF);
        reply[4] = origPacket[4]; reply[5] = origPacket[5];
        reply[6] = 0x40; reply[7] = 0x00;
        reply[8] = 64;
        reply[9] = 17;
        reply[10] = 0;   reply[11] = 0;

        System.arraycopy(origPacket, 16, reply, 12, 4);
        System.arraycopy(origPacket, 12, reply, 16, 4);

        int checksum = ipv4Checksum(reply, 0, 20);
        reply[10] = (byte) (checksum >> 8);
        reply[11] = (byte) (checksum & 0xFF);

        reply[20] = (byte) (DNS_PORT >> 8);
        reply[21] = (byte) (DNS_PORT & 0xFF);
        reply[22] = (byte) (srcPort >> 8);
        reply[23] = (byte) (srcPort & 0xFF);
        int udpLen = 8 + dnsPayload.length;
        reply[24] = (byte) (udpLen >> 8);
        reply[25] = (byte) (udpLen & 0xFF);
        reply[26] = 0; reply[27] = 0;

        System.arraycopy(dnsPayload, 0, reply, 28, dnsPayload.length);
        return reply;
    }

    private int ipv4Checksum(byte[] data, int offset, int length) {
        int sum = 0;
        for (int i = offset; i < offset + length - 1; i += 2) {
            sum += ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
        }
        if ((length & 1) != 0) {
            sum += (data[offset + length - 1] & 0xFF) << 8;
        }
        while ((sum >> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >> 16);
        }
        return ~sum & 0xFFFF;
    }
}
