package ru.miacomsoft.cv60.util;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class NetworkUtils {
    private NetworkUtils() {
    }

    public static List<String> getLocalIpv4Addresses() {
        List<String> result = new ArrayList<>();
        try {
            for (NetworkInterface networkInterface : Collections.list(
                    NetworkInterface.getNetworkInterfaces())) {
                if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                    continue;
                }
                for (InetAddress address : Collections.list(
                        networkInterface.getInetAddresses())) {
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        String hostAddress = address.getHostAddress();
                        if (!result.contains(hostAddress)) {
                            result.add(hostAddress);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Collections.sort(result, new Comparator<String>() {
            @Override
            public int compare(String left, String right) {
                return score(right) - score(left);
            }

            private int score(String address) {
                if (address.startsWith("192.168.")) {
                    return 3;
                }
                if (address.startsWith("10.") || address.startsWith("172.")) {
                    return 2;
                }
                return 1;
            }
        });
        return result;
    }

    public static String getPrimaryIpv4Address() {
        List<String> addresses = getLocalIpv4Addresses();
        return addresses.isEmpty() ? "127.0.0.1" : addresses.get(0);
    }
}
