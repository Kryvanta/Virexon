// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.privilege;

interface IVirexonShellService {
    void destroy() = 16777114;
    String exec(String command, long timeoutMs) = 1;
}
