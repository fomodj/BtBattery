package com.fomodj.bc1battery;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

final class BatteryProtocol {
    private static final int BATTERY = 0x02;

    record Levels(int left, int right) {
        boolean hasReading() {
            return left >= 0 || right >= 0;
        }

        String text() {
            return "左 " + format(left) + " · 右 " + format(right);
        }

        static String format(int level) {
            return level >= 0 ? level + "%" : "—";
        }
    }

    private BatteryProtocol() {}

    static byte[] query() {
        byte[] packet = {0x78, (byte) 0x9c, 0, 10, 2, 1, 1, BATTERY, 0, 0};
        int crc = checksum(packet, packet.length - 2);
        packet[8] = (byte) (crc >>> 8);
        packet[9] = (byte) crc;
        return packet;
    }

    static Levels read(InputStream input) throws IOException {
        while (true) {
            if (next(input) != 0x78) continue;
            int second;
            do {
                second = next(input);
            } while (second == 0x78);
            if (second != 0x9c) continue;

            int high = next(input);
            int low = next(input);
            int size = (high << 8) | low;
            if (size < 9 || size > 300) continue;
            byte[] buffer = new byte[size];
            buffer[0] = 0x78;
            buffer[1] = (byte) 0x9c;
            buffer[2] = (byte) high;
            buffer[3] = (byte) low;
            for (int offset = 4; offset < size; ) {
                int read = input.read(buffer, offset, size - offset);
                if (read < 0) throw new EOFException("BC1 已关闭连接");
                offset += read;
            }
            Levels levels = decode(buffer);
            if (levels != null) return levels;
        }
    }

    static Levels decode(byte[] packet) {
        int end = packet.length - 2;
        if (end < 7 || packet[0] != 0x78 || unsigned(packet[1]) != 0x9c ||
                ((unsigned(packet[2]) << 8) | unsigned(packet[3])) != packet.length) return null;
        int kind = unsigned(packet[5]);
        if (kind != 1 && kind != 3) return null;
        if (checksum(packet, end) != ((unsigned(packet[end]) << 8) | unsigned(packet[end + 1]))) return null;

        for (int i = 6; i < end; ) {
            int count = unsigned(packet[i++]);
            if (count == 0 || count > end - i) break;
            if (count >= 5 && unsigned(packet[i]) == BATTERY) {
                return new Levels(percentage(packet[i + 1]), percentage(packet[i + 3]));
            }
            i += count;
        }
        return null;
    }

    static int checksum(byte[] data, int limit) {
        int crc = 0xffff;
        for (int i = 0; i < limit; i++) {
            crc ^= unsigned(data[i]);
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc >>> 1) ^ ((crc & 1) == 0 ? 0 : 0xa001);
            }
        }
        return crc;
    }

    private static int percentage(byte value) {
        int number = unsigned(value);
        return number <= 100 ? number : -1;
    }

    private static int unsigned(byte value) {
        return value & 0xff;
    }

    private static int next(InputStream input) throws IOException {
        int value = input.read();
        if (value < 0) throw new EOFException("BC1 已关闭连接");
        return value;
    }
}
