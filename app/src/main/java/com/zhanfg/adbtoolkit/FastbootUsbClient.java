package com.zhanfg.adbtoolkit;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class FastbootUsbClient implements Closeable {
    private final UsbDeviceConnection connection;
    private final UsbInterface intf;
    private final UsbEndpoint epIn;
    private final UsbEndpoint epOut;

    FastbootUsbClient(UsbManager manager, UsbDevice device) throws IOException {
        UsbInterface found = findFastbootInterface(device);
        if (found == null) throw new IOException("Fastboot interface not found");
        UsbDeviceConnection c = manager.openDevice(device);
        if (c == null) throw new IOException("Unable to open USB device");
        if (!c.claimInterface(found, true)) {
            c.close();
            throw new IOException("Unable to claim Fastboot interface");
        }
        UsbEndpoint in = null;
        UsbEndpoint out = null;
        for (int i = 0; i < found.getEndpointCount(); i++) {
            UsbEndpoint ep = found.getEndpoint(i);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
            else if (ep.getDirection() == UsbConstants.USB_DIR_OUT) out = ep;
        }
        if (in == null || out == null) {
            c.releaseInterface(found);
            c.close();
            throw new IOException("Fastboot bulk endpoints not found");
        }
        connection = c;
        intf = found;
        epIn = in;
        epOut = out;
    }

    static UsbInterface findFastbootInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == 0xff &&
                    intf.getInterfaceSubclass() == 0x42 &&
                    intf.getInterfaceProtocol() == 0x03) {
                return intf;
            }
        }
        return null;
    }

    synchronized String command(String command) throws IOException {
        byte[] tx = command.getBytes(StandardCharsets.US_ASCII);
        if (tx.length > 64) throw new IOException("Fastboot command exceeds 64 bytes");
        int sent = connection.bulkTransfer(epOut, tx, tx.length, 5000);
        if (sent != tx.length) throw new IOException("Fastboot write failed: " + sent + "/" + tx.length);

        StringBuilder info = new StringBuilder();
        byte[] rx = new byte[64];
        while (true) {
            int n = connection.bulkTransfer(epIn, rx, rx.length, 10000);
            if (n < 4) throw new IOException("Fastboot response timeout or truncated response");
            String packet = new String(rx, 0, n, StandardCharsets.US_ASCII);
            String status = packet.substring(0, 4);
            String payload = packet.substring(4);
            if ("INFO".equals(status) || "TEXT".equals(status)) {
                if (info.length() > 0) info.append('\n');
                info.append(payload);
                continue;
            }
            if ("OKAY".equals(status)) {
                if (info.length() > 0 && !payload.isEmpty()) info.append('\n');
                if (!payload.isEmpty()) info.append(payload);
                return info.toString();
            }
            if ("FAIL".equals(status)) throw new IOException("Fastboot FAIL: " + payload);
            if ("DATA".equals(status)) throw new IOException("DATA phase is not enabled in this alpha build");
            throw new IOException("Unknown Fastboot response: " + packet);
        }
    }

    @Override
    public void close() {
        connection.releaseInterface(intf);
        connection.close();
    }
}
