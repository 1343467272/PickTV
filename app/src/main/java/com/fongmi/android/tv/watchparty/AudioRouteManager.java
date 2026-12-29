package com.fongmi.android.tv.watchparty;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

public final class AudioRouteManager {

    public record Route(int type, String name) {
    }

    private AudioRouteManager() {
    }

    public static List<Route> routes(Context context) {
        AudioManager manager = context.getSystemService(AudioManager.class);
        List<Route> routes = new ArrayList<>();
        List<AudioDeviceInfo> devices = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? manager.getAvailableCommunicationDevices()
                : List.of(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS));
        for (AudioDeviceInfo device : devices) {
            if (!isCommunicationRoute(device.getType()) || contains(routes, device.getType(), device.getProductName().toString())) continue;
            routes.add(new Route(device.getType(), device.getProductName().toString()));
        }
        if (routes.stream().noneMatch(route -> route.type() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)) {
            routes.add(0, new Route(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"));
        }
        return routes;
    }

    public static boolean select(Context context, Route route) {
        AudioManager manager = context.getSystemService(AudioManager.class);
        manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (AudioDeviceInfo device : manager.getAvailableCommunicationDevices()) {
                if (device.getType() == route.type() && device.getProductName().toString().equals(route.name())) return manager.setCommunicationDevice(device);
            }
            for (AudioDeviceInfo device : manager.getAvailableCommunicationDevices()) {
                if (device.getType() == route.type()) return manager.setCommunicationDevice(device);
            }
            return false;
        }
        if (isBluetooth(route.type())) {
            manager.setSpeakerphoneOn(false);
            manager.startBluetoothSco();
            manager.setBluetoothScoOn(true);
        } else {
            manager.stopBluetoothSco();
            manager.setBluetoothScoOn(false);
            manager.setSpeakerphoneOn(route.type() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        }
        return true;
    }

    public static void reset(Context context) {
        AudioManager manager = context.getSystemService(AudioManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.clearCommunicationDevice();
        else {
            manager.stopBluetoothSco();
            manager.setBluetoothScoOn(false);
            manager.setSpeakerphoneOn(false);
        }
        manager.setMode(AudioManager.MODE_NORMAL);
    }

    private static boolean contains(List<Route> routes, int type, String name) {
        return routes.stream().anyMatch(route -> route.type() == type && route.name().equals(name));
    }

    private static boolean isCommunicationRoute(int type) {
        return type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                || type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || isBluetooth(type);
    }

    private static boolean isBluetooth(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER);
    }
}
