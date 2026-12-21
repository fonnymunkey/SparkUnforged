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

package me.lucko.spark.common.monitor.cpu;

import me.lucko.spark.common.monitor.LinuxProc;
import me.lucko.spark.common.monitor.MacosSysctl;
import me.lucko.spark.common.monitor.WindowsRegistry;

public enum CpuInfo {
    ;

    private static final String MODEL = detectModel();

    /**
     * Queries the CPU model.
     *
     * @return the cpu model
     */
    public static String queryCpuModel() {
        return MODEL;
    }

    private static String detectModel() {
        String os = System.getProperty("os.name", "");
        if (os.startsWith("Windows")) {
            String model = WindowsRegistry.cpuName();
            return model == null ? "" : model;
        }
        if (os.equals("Mac OS X") || os.equals("macOS")) {
            String model = MacosSysctl.read("machdep.cpu.brand_string");
            return model == null ? "" : model;
        }
        if (os.equals("Linux")) {
            for (String line : LinuxProc.CPUINFO.read()) {
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                String key = line.substring(0, colon).trim();
                if (key.equals("model name") || key.equals("Processor")) {
                    return line.substring(colon + 1).trim();
                }
            }
        }
        return "";
    }

}
