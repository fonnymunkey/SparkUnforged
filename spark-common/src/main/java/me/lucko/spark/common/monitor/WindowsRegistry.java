/*
 * This file is part of spark.
 *
 *  Copyright (c) lucko (Luck) <luck@lucko.me>
 *  Copyright (c) contributors
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package me.lucko.spark.common.monitor;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import org.checkerframework.checker.nullness.qual.Nullable;

public final class WindowsRegistry {
    private WindowsRegistry() {
    }

    public static @Nullable String currentVersion(String value) {
        return read("SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion", value);
    }

    public static @Nullable String cpuName() {
        return read("HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0", "ProcessorNameString");
    }

    private static @Nullable String read(String key, String value) {
        try {
            char[] data = new char[256];
            int result = Advapi32.INSTANCE.RegGetValueW(Advapi32.HKEY_LOCAL_MACHINE, new WString(key), new WString(value),
                    Advapi32.RRF_RT_REG_SZ | Advapi32.RRF_SUBKEY_WOW6464KEY, null, data, new IntByReference(data.length * Character.BYTES));
            if (result != 0) {
                return null;
            }
            String text = Native.toString(data).trim();
            return text.isEmpty() ? null : text;
        } catch (LinkageError | SecurityException | UnsupportedOperationException e) {
            return null;
        }
    }

    private interface Advapi32 extends StdCallLibrary {
        Advapi32 INSTANCE = Native.loadLibrary("Advapi32", Advapi32.class);
        Pointer HKEY_LOCAL_MACHINE = Pointer.createConstant((long) 0x80000002);
        int RRF_RT_REG_SZ = 0x00000002;
        int RRF_SUBKEY_WOW6464KEY = 0x00010000;

        int RegGetValueW(Pointer key, WString subKey, WString value, int flags, Pointer type, char[] data, IntByReference size);
    }
}

