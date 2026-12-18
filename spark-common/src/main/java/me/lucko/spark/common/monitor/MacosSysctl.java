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

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.NativeLongByReference;
import org.checkerframework.checker.nullness.qual.Nullable;

public final class MacosSysctl {
    private MacosSysctl() {
    }

    public static @Nullable String read(String name) {
        try {
            byte[] data = new byte[256];
            NativeLongByReference size = new NativeLongByReference(new NativeLong(data.length));
            if (LibSystem.INSTANCE.sysctlbyname(name, data, size, null, new NativeLong(0)) != 0) {
                return null;
            }
            String text = Native.toString(data, "UTF-8").trim();
            return text.isEmpty() ? null : text;
        } catch (LinkageError | SecurityException | UnsupportedOperationException e) {
            return null;
        }
    }

    private interface LibSystem extends Library {
        LibSystem INSTANCE = Native.loadLibrary(LibSystem.class);

        int sysctlbyname(String name, byte[] data, NativeLongByReference size, Pointer newValue, NativeLong newSize);
    }
}

