package com.fomodj.bc1battery;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import static org.junit.Assert.*;

public class BatteryProtocolTest {
    @Test public void parsesDifferentPercentagesIncludingZero() {
        assertEquals(new BatteryProtocol.Levels(82, 67), BatteryProtocol.decode(report(82, 67)));
        assertEquals(new BatteryProtocol.Levels(0, 100), BatteryProtocol.decode(report(0, 100)));
    }

    @Test public void ignoresUnavailableValuesAndBadChecksum() {
        byte[] report = report(255, 64);
        assertEquals(new BatteryProtocol.Levels(-1, 64), BatteryProtocol.decode(report));
        report[8] ^= 1;
        assertNull(BatteryProtocol.decode(report));
    }

    @Test public void skipsOtherFramesAndResynchronizes() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(new byte[]{0, 0x78, 0x78});
        stream.write(BatteryProtocol.query());
        stream.write(report(33, 95));
        assertEquals(new BatteryProtocol.Levels(33, 95), BatteryProtocol.read(new ByteArrayInputStream(stream.toByteArray())));
    }

    private byte[] report(int left, int right) {
        byte[] packet = {0x78, (byte) 0x9c, 0, 14, 2, 1, 5, 2, (byte) left, 0, (byte) right, 80, 0, 0};
        int crc = BatteryProtocol.checksum(packet, 12);
        packet[12] = (byte) (crc >>> 8);
        packet[13] = (byte) crc;
        return packet;
    }
}
