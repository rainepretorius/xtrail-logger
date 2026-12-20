package net.pretoriusse.xtlogger;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;

import net.pretoriusse.xtlogger.core.Elm;
import net.pretoriusse.xtlogger.core.Transport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Bluetooth LE link to the ELM327 (service FFF0: write FFF2, notify FFF1 on this adapter; others are found too). */
@SuppressLint("MissingPermission")
public class BleTransport extends BluetoothGattCallback implements Transport {
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Object lock = new Object();
    private final StringBuilder buf = new StringBuilder();
    private final Semaphore writeDone = new Semaphore(0);
    private final CountDownLatch connected = new CountDownLatch(1);
    private final CountDownLatch discovered = new CountDownLatch(1);
    private final CountDownLatch descWritten = new CountDownLatch(1);
    private volatile boolean up = false;
    private volatile boolean down = false;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic wChar, nChar;
    private int writeType;

    /** Connects (3 attempts, like the desktop program). */
    public static BleTransport open(Context ctx, String mac, Elm.Log log) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            log.log("Connecting to " + mac + " over Bluetooth LE (attempt " + attempt + "/3) ...");
            BleTransport t = new BleTransport();
            try {
                t.connect(ctx, mac);
                log.log("Bluetooth connected.");
                return t;
            } catch (IOException e) {
                last = e;
                log.log("  failed: " + e.getMessage());
                t.close();
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new IOException("could not connect to " + mac + ": " + (last == null ? "" : last.getMessage()));
    }

    private void connect(Context ctx, String mac) throws IOException {
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) throw new IOException("Bluetooth is off");
        BluetoothDevice dev = ad.getRemoteDevice(mac.toUpperCase(Locale.ROOT));
        gatt = dev.connectGatt(ctx.getApplicationContext(), false, this, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) throw new IOException("connectGatt failed");
        await(connected, 15, "no connection");
        if (!gatt.discoverServices()) throw new IOException("service discovery did not start");
        await(discovered, 15, "no services");
        pickChars();
        if (wChar == null || nChar == null) throw new IOException("adapter has no usable write/notify characteristic");
        int p = wChar.getProperties();
        boolean noResp = (p & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                && (p & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0;
        writeType = noResp ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        gatt.setCharacteristicNotification(nChar, true);
        BluetoothGattDescriptor d = nChar.getDescriptor(CCCD);
        if (d != null) {
            byte[] v = (nChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
            if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(d, v);
            else {
                d.setValue(v);
                gatt.writeDescriptor(d);
            }
            await(descWritten, 5, "notifications not enabled");
        }
        gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); // shorter radio interval: faster logging
        up = true;
    }

    private void await(CountDownLatch l, int s, String what) throws IOException {
        try {
            if (!l.await(s, TimeUnit.SECONDS) || down) throw new IOException(what);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    private static int rank(BluetoothGattCharacteristic c, String[] prefs) {
        String u = c.getUuid().toString().toLowerCase(Locale.ROOT);
        for (int i = 0; i < prefs.length; i++) if (u.contains(prefs[i])) return i;
        return prefs.length;
    }

    private void pickChars() {
        List<BluetoothGattCharacteristic> writes = new ArrayList<>(), notifies = new ArrayList<>();
        for (BluetoothGattService s : gatt.getServices()) {
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                String u = c.getUuid().toString().toLowerCase(Locale.ROOT);
                if (u.startsWith("00002a") || u.startsWith("00002b")) continue;
                int p = c.getProperties();
                if ((p & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0)
                    writes.add(c);
                if ((p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0)
                    notifies.add(c);
            }
        }
        String[] np = {"fff1", "ffe1", "fff4"}, wp = {"fff2", "ffe1", "fff1"};
        notifies.sort((a, b) -> rank(a, np) - rank(b, np));
        writes.sort((a, b) -> rank(a, wp) - rank(b, wp));
        wChar = writes.isEmpty() ? null : writes.get(0);
        nChar = notifies.isEmpty() ? null : notifies.get(0);
    }

    // ------------------------------------------------------------------ Transport
    @Override
    public String send(String cmd, long timeoutMs) throws IOException {
        if (!up || down) throw new IOException("disconnected");
        synchronized (lock) {
            buf.setLength(0);
        }
        byte[] data = (cmd + "\r").getBytes(StandardCharsets.US_ASCII);
        writeDone.drainPermits();
        boolean ok;
        if (Build.VERSION.SDK_INT >= 33) {
            ok = gatt.writeCharacteristic(wChar, data, writeType) == BluetoothGatt.GATT_SUCCESS;
        } else {
            wChar.setWriteType(writeType);
            wChar.setValue(data);
            ok = gatt.writeCharacteristic(wChar);
        }
        if (!ok) throw new IOException("write failed");
        try {
            writeDone.tryAcquire(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (buf.indexOf(">") < 0) {
                if (down) throw new IOException("disconnected");
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return Transport.clean(buf.toString());
        }
    }

    @Override
    public void close() {
        up = false;
        try {
            if (gatt != null) {
                gatt.disconnect();
                gatt.close();
            }
        } catch (Exception ignored) {
        }
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    // ------------------------------------------------------------------ callbacks
    @Override
    public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            connected.countDown();
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            down = true;
            connected.countDown();
            discovered.countDown();
            descWritten.countDown();
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt g, int status) {
        discovered.countDown();
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
        descWritten.countDown();
    }

    @Override
    public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
        writeDone.release();
    }

    private void append(byte[] v) {
        if (v == null) return;
        synchronized (lock) {
            buf.append(new String(v, StandardCharsets.ISO_8859_1));
            if (buf.indexOf(">") >= 0) lock.notifyAll();
        }
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
        append(value); // Android 13 and later
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
        if (Build.VERSION.SDK_INT < 33) append(c.getValue()); // Android 10 to 12
    }
}
