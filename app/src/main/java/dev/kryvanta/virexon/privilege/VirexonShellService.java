// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.privilege;

import java.util.Arrays;

/**
 * Shizuku UserService running under UID 2000 (shell) or UID 0 (root) for Virexon.
 */
public final class VirexonShellService extends IVirexonShellService.Stub {

    @Override
    public void destroy() {
        System.exit(0);
    }

    @Override
    public String exec(String command, long timeoutMs) {
        ShellProcessRunner.Result res = ShellProcessRunner.run(
                Arrays.asList("/system/bin/sh", "-c", command),
                null,
                timeoutMs,
                "virexon-shizuku",
                false
        );
        return res.exitCode + "\u0000" + res.stdout + "\u0000" + res.stderr;
    }
}
