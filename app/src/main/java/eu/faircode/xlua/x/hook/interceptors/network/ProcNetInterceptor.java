package eu.faircode.xlua.x.hook.interceptors.network;

import android.os.Build;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.XParam;
import eu.faircode.xlua.tools.FileReaderEx;
import eu.faircode.xlua.utilities.FileUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.GroupedMap;
import eu.faircode.xlua.x.network.NetRandom;
import eu.faircode.xlua.x.network.NetUtils;
import eu.faircode.xlua.x.xlua.LibUtil;

/**
 * /proc/net/route and /proc/net/fib_trie, Android 9 and below only.
 *
 * These two files predate the Java API and are still what an older app reaches for when it wants to
 * know which network it is on: /proc/net/route holds the routing table (the default route's gateway is
 * the router, and an on-link row carries the local subnet), /proc/net/fib_trie holds the same
 * information as a prefix tree, in plain dotted quads. Neither was reached by any hook, so on a device
 * where they are readable the real subnet and the real gateway went out while every Java level value
 * was fake.
 *
 * The real file is read through the descriptor the caller just opened and rewritten: only the addresses
 * change, so the structure, the interface name, the flags and the metrics stay those of this device and
 * a parser cannot tell the file has been touched.
 *
 * On Android 10 and later SELinux denies these files to apps, so there is nothing to rewrite and
 * interceptProcNetOpen() steps aside - the hook entries carry maxSdk 28 as well.
 */
public class ProcNetInterceptor {
    private static final String TAG = LibUtil.generateTag(ProcNetInterceptor.class);

    private static final String PROC_NET_ROUTE = "/proc/net/route";
    private static final String PROC_NET_FIB_TRIE = "/proc/net/fib_trie";

    /** Any dotted quad, which in fib_trie is a prefix, a host or a mask. */
    private static final Pattern V4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    /** 255.255.255.0 as an address; intToHex prints it the way the kernel does, "00FFFFFF". */
    private static final int MASK_24 = 0xFFFFFF00;

    public static boolean interceptProcNetOpen(XParam param) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                return false;

            Object res = param.getResult();
            if (!(res instanceof FileDescriptor))
                return false;

            Object arg = param.getArgument(0);
            if (!(arg instanceof String))
                return false;

            String path = (String) arg;
            boolean route = path.endsWith(PROC_NET_ROUTE);
            boolean trie = path.endsWith(PROC_NET_FIB_TRIE);
            if (!route && !trie)
                return false;

            FileDescriptor fd = (FileDescriptor) res;
            String real = FileReaderEx.readFileAsString(fd, true);
            if (Str.isEmpty(real))
                return false;

            String fakeHost = fakeHostV4(param);
            String fake = route ? rewriteRouteTable(real, fakeHost) : rewriteFibTrie(real, fakeHost);
            if (Str.isEmpty(fake) || fake.equals(real))
                return false;

            File fakeFile = FileUtil.generateTempFakeFile(fake);
            if (fakeFile == null)
                return false;

            int flags = tryIntArgument(param, 1);
            int mode = tryIntArgument(param, 2);
            if (flags == 0)
                flags = OsConstants.O_RDONLY;

            FileReaderEx.closeQuietly(fd);
            // the fake file, not the requested path: reopening the path is what this family of hooks did
            // wrong before, and it handed the caller the real file back after all the work
            FileDescriptor fakeFd = Os.open(fakeFile.getAbsolutePath(), flags, mode);
            if (fakeFd == null)
                return false;

            param.setResult(fakeFd);
            if (DebugUtil.isDebug())
                Log.d(TAG, "[PROC NET] Rewrote " + path + "\nOld=\n" + real + "\nNew=\n" + fake);

            return true;
        } catch (Throwable e) {
            // a permission denial lands here: Os.open on the fake file, or the read of the real one.
            // Either way the app keeps the real routing table, so this is reported and not just logged
            Log.e(TAG, "Failed to rewrite a /proc/net file, Error=" + e);
            param.reportHookFailure("ProcNetInterceptor.open", e);
            return false;
        }
    }

    /**
     * The IPv4 this app is being answered with everywhere else, created once and pushed into the group
     * map so the routing table cannot disagree with NetworkInterface, LinkProperties or DhcpInfo.
     */
    static String fakeHostV4(XParam param) {
        GroupedMap map = param.getGroupedMap(NetUtils.GROUP_NAME);
        String name = NetUtils.ASSUMED_WIFI_NET_INF_NAME;

        String fake = map.getValueOrSetting(name, null, param, "network.host.address");
        if (Str.isEmpty(fake) || !fake.contains(".") || fake.contains(":")) {
            fake = NetRandom.generateRandomPrivateIPv4();
            map.pushValue(NetUtils.GROUP_NAME, name, fake);
        }

        return fake;
    }

    /** "192.168.5.100" -> "192.168.5.0", the fake /24 the rest of the network hooks use. */
    static String subnetOf(String address) {
        String[] parts = address.split("\\.");
        return parts.length == 4 ? parts[0] + "." + parts[1] + "." + parts[2] + ".0" : null;
    }

    /** "192.168.5.100" -> "192.168.5.1", the same rule the gateway rewrite in LinkProperties uses. */
    static String gatewayOf(String address) {
        String[] parts = address.split("\\.");
        return parts.length == 4 ? parts[0] + "." + parts[1] + "." + parts[2] + ".1" : null;
    }

    static String rewriteRouteTable(String real, String fakeHost) {
        String fakeSubnet = subnetOf(fakeHost);
        String fakeGateway = gatewayOf(fakeHost);
        if (fakeSubnet == null || fakeGateway == null || !isSiteLocalV4(fakeHost))
            return null;

        StringBuilder out = new StringBuilder(real.length() + 128);
        String[] lines = real.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0 || line.trim().isEmpty()) {
                // the kernel's own header, kept as it is
                out.append(line).append('\n');
                continue;
            }

            String[] cols = line.trim().split("\\s+");
            if (cols.length < 8) {
                out.append(line).append('\n');
                continue;
            }

            int destination = hexToInt(cols[1]);
            int mask = hexToInt(cols[7]);

            if (destination == 0) {
                // the default route: this gateway names the network the device is on
                cols[2] = intToHex(ipToInt(fakeGateway));
            } else if (isSiteLocalV4(destination)) {
                if (mask == 0xFFFFFFFF) {
                    // a host route to this device, not to a network
                    cols[1] = intToHex(ipToInt(fakeHost));
                } else {
                    cols[1] = intToHex(ipToInt(fakeSubnet));
                    cols[7] = intToHex(MASK_24);
                    if (hexToInt(cols[2]) != 0)
                        cols[2] = intToHex(ipToInt(fakeGateway));
                }
            }

            for (int c = 0; c < cols.length; c++) {
                if (c > 0)
                    out.append('\t');

                out.append(cols[c]);
            }
            out.append('\n');
        }

        return out.toString();
    }

    /**
     * fib_trie is the same table as a prefix tree in plain dotted quads. Replacing the private addresses
     * and leaving every other byte alone keeps the shape of whatever kernel this is.
     */
    static String rewriteFibTrie(String real, String fakeHost) {
        String fakeSubnet = subnetOf(fakeHost);
        if (fakeSubnet == null || !isSiteLocalV4(fakeHost))
            return null;

        Matcher m = V4.matcher(real);
        StringBuffer out = new StringBuffer(real.length() + 64);
        while (m.find()) {
            String found = m.group();
            String replacement = found;

            if (isSiteLocalV4(found)) {
                // ".0" is a network, anything else in this file is a host
                replacement = found.endsWith(".0") ? fakeSubnet : fakeHost;
            }

            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static int tryIntArgument(XParam param, int index) {
        try {
            Object value = param.getArgument(index);
            return value instanceof Integer ? (Integer) value : 0;
        } catch (Throwable e) {
            return 0;
        }
    }

    /** 0101A8C0 -> 192.168.1.1: the kernel prints the word little endian. */
    private static int hexToInt(String hex) {
        try {
            return Integer.reverseBytes((int) Long.parseLong(hex, 16));
        } catch (Throwable e) {
            return 0;
        }
    }

    private static String intToHex(int address) {
        return String.format("%08X", Integer.reverseBytes(address));
    }

    private static int ipToInt(String address) {
        String[] parts = address.split("\\.");
        if (parts.length != 4)
            return 0;

        try {
            return (Integer.parseInt(parts[0]) << 24)
                    | (Integer.parseInt(parts[1]) << 16)
                    | (Integer.parseInt(parts[2]) << 8)
                    | Integer.parseInt(parts[3]);
        } catch (Throwable e) {
            return 0;
        }
    }

    /** 10/8, 172.16/12, 192.168/16 - the same ranges InetAddress.isSiteLocalAddress reports. */
    private static boolean isSiteLocalV4(String address) { return isSiteLocalV4(ipToInt(address)); }
    private static boolean isSiteLocalV4(int address) {
        return (address & 0xFF000000) == 0x0A000000
                || (address & 0xFFF00000) == 0xAC100000
                || (address & 0xFFFF0000) == 0xC0A80000;
    }
}
