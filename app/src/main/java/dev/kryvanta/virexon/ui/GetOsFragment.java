// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.ui;

import com.winlator.cmod.MainActivity;
import com.winlator.cmod.R;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

/**
 * Kryvanta VM Suite Get OS catalog for Windows ARM64 images and VirtIO drivers.
 */
public class GetOsFragment extends Fragment {

    private int selectedIndex = 0;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.suite_get_os_fragment, container, false);

        View[] rows = {
                root.findViewById(R.id.RowGetOsWin11),
                root.findViewById(R.id.RowGetOsWin10),
                root.findViewById(R.id.RowGetOsVirtio),
                root.findViewById(R.id.RowGetOsUefi)
        };
        View[] checks = {
                root.findViewById(R.id.CheckGetOsWin11),
                root.findViewById(R.id.CheckGetOsWin10),
                root.findViewById(R.id.CheckGetOsVirtio),
                root.findViewById(R.id.CheckGetOsUefi)
        };

        Runnable syncRows = () -> {
            for (int i = 0; i < rows.length; i++) {
                boolean active = i == selectedIndex;
                if (rows[i] != null) {
                    rows[i].setBackgroundResource(active ? R.drawable.suite_item_selected_bg : R.drawable.suite_item_bg);
                }
                if (checks[i] != null) {
                    checks[i].setVisibility(active ? View.VISIBLE : View.GONE);
                }
            }
        };

        for (int i = 0; i < rows.length; i++) {
            final int idx = i;
            if (rows[i] != null) {
                rows[i].setOnClickListener(v -> {
                    selectedIndex = idx;
                    syncRows.run();
                });
            }
        }
        syncRows.run();

        View btCreate = root.findViewById(R.id.BTGetOsCreateVm);
        if (btCreate != null) {
            btCreate.setOnClickListener(v -> {
                if (getActivity() instanceof MainActivity) {
                    ((MainActivity) getActivity()).openVmCreateFromCatalog();
                }
            });
        }

        View btOfficial = root.findViewById(R.id.BTGetOsOfficialIso);
        if (btOfficial != null) {
            btOfficial.setOnClickListener(v -> {
                String url = selectedIndex == 2
                        ? "https://fedorapeople.org/groups/virt/virtio-win/direct-downloads/stable-virtio/"
                        : "https://www.microsoft.com/software-download/windows11arm64";
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            });
        }

        return root;
    }
}
