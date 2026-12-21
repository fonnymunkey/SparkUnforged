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

package me.lucko.spark.common.monitor.os;

import me.lucko.spark.common.monitor.LinuxProc;
import me.lucko.spark.common.monitor.MacosSysctl;
import me.lucko.spark.common.monitor.WindowsRegistry;

/**
 * Small utility to query the operating system name & version.
 */
public final class OperatingSystemInfo {
    private static final OperatingSystemInfo SYSTEM = detect();

    private final String name;
    private final String version;
    private final String arch;

    public OperatingSystemInfo(String name, String version, String arch) {
        this.name = name;
        this.version = version;
        this.arch = arch;
    }

    public String name() {
        return this.name;
    }

    public String version() {
        return this.version;
    }

    public String arch() {
        return this.arch;
    }

    public static OperatingSystemInfo poll() {
        return SYSTEM;
    }

    private static OperatingSystemInfo detect() {
        String name = System.getProperty("os.name", "unknown");
        String version = System.getProperty("os.version", "unknown");
        String arch = System.getProperty("os.arch", "unknown");

        if (name.startsWith("Windows")) {
            String product = WindowsRegistry.currentVersion("ProductName");
            if (product != null) {
                name = product;
            }
            String build = WindowsRegistry.currentVersion("CurrentBuildNumber");
            if (build != null && build.matches("[0-9]{1,9}")) {
                int number = Integer.parseInt(build);
                if (number >= 22000 && name.startsWith("Windows 10")) {
                    name = "Windows 11" + name.substring("Windows 10".length());
                }
                String kernel = number >= 10240 ? "10.0" : WindowsRegistry.currentVersion("CurrentVersion");
                if (kernel != null) {
                    version = kernel + "." + build;
                }
            }
        } else if (name.equals("Mac OS X") || name.equals("macOS")) {
            String productVersion = MacosSysctl.read("kern.osproductversion");
            if (productVersion != null) {
                version = productVersion;
            }
        } else if (name.equals("Linux")) {
            name = linuxDistribution();
        }

        return new OperatingSystemInfo(name, version, arch);
    }

    private static String linuxDistribution() {
        String prefix = "PRETTY_NAME=";
        for (String line : LinuxProc.OSINFO.read()) {
            if (!line.startsWith(prefix)) {
                continue;
            }
            String name = line.substring(prefix.length()).trim();
            if (name.length() >= 2) {
                char first = name.charAt(0);
                if ((first == '"' || first == '\'') && name.charAt(name.length() - 1) == first) {
                    name = name.substring(1, name.length() - 1);
                }
            }
            if (!name.isEmpty()) {
                return name;
            }
        }
        return "Linux";
    }
}
