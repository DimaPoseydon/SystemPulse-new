# SystemPulse for Windows x64

## Installation and updates

1. Back up your SQLite database and exit the old copy, including the tray icon.
2. Extract **SystemPulse-Windows-x64.zip** to a new folder. Keep the entire folder together.
3. Launch SystemPulse.exe. This build is unsigned. If you use Windows startup, enable it in the new copy and save.

## Design

Click **Design** in the top right or open **Settings**. Your choice is saved immediately.

- **Pulse** shows the temperature trend, available fan speeds, network and a component table. The lightning icon opens stress tests.
- **Balance** displays hardware details and resource charts. Use Monitoring for hardware details and Tools for processes and tests. The pause button freezes the main chart only.
- **Retro** shows CPU usage, memory and graphics meters, a CPU thermometer and a status badge. Use Sections for all pages.
- **Compact** displays six charts with one-minute lows and highs. Click Mini window to shrink the dashboard. Use Always on top to keep it visible.

Click the score ring, the Retro status badge or the Compact heading to see the calculation. The score reflects current thermal headroom, RAM pressure and system drive space. It requires a recent CPU temperature reading. Unavailable inputs are listed separately. It cannot certify hardware health. Stress-test safety controls are independent of this estimate. Longer graph periods use the local database. No values are invented for gaps in the history.

## Access to sensors

If your CPU temperature only appears with elevated access, exit the app and right-click a trusted copy of **SystemPulse.exe**. Choose **Run as administrator**. Verify the privilege level in **About** and check **Sensors** before starting a test. A different Windows account has its own settings and history. The optional PawnIO driver is never installed automatically.

## Temperature report

Open **Reports** and select a run from the history. The first lines show the verdict and the reason. The hottest reading for each component is compared with the limit configured for that run. Rows marked “Reference only” do not control the test. An interrupted test does not establish a hardware fault.

Choose **Brief report** (default) or **Full report**, then select PDF, HTML, CSV or JSON. Use **Export test** for the selected run or **System snapshot** for current readings. Both controls apply to both buttons.

The brief report includes temperatures, load, key hardware details and, for tests, the verdict. The full report adds system details and sensor sources for a snapshot, or settings, errors and temperature statistics for a test. Test charts are available in full PDF and HTML reports. Full CSV and JSON exports include individual recorded samples. Check device names, IP and MAC addresses before sharing. Choose a new filename. The SQLite backup remains independent of the report options.

## Switching language

In **Настройки → Язык**, choose **English**. This changes the interface and saves the language immediately. Use **Save** for other settings. Past event log entries retain the language used when they were recorded.

## Network

Check download and upload rates in Mbps and use the time controls to pause the graph or change its range. The connection speed next to an adapter name is the link capacity. The overview lists up to two active adapters, preferring physical connections. Open **Adapter counters** for details. Use search or the **All** filter in the Windows device list to find system adapters.

## Processes

The list and details panel show icons from the application files. A letter appears when Windows restricts access or the executable has no icon.

Search by name or PID, then click a column heading to sort. Apps filters for processes with visible top-level windows. Active filters for measured I/O or at least 0.1% CPU usage. Pause freezes the view while monitoring continues. Refresh requests another sample.

The charts show system CPU, memory, disk reads and disk writes. When disk counters are unavailable, the last two charts switch to process and thread counts. The table shows each process's CPU share across all logical processors, resident memory and I/O rates. Process I/O includes transfers to other devices, so totals can differ from disk charts. A dash means a counter is unavailable or still needs a second sample.

Double-click a row or press Enter to inspect parent PID, start time, threads, uptime and total bytes transferred. Ctrl+C copies details. The folder button opens the program's directory when accessible. Switch to and Close window apply to eligible windows owned by your account. Closing requires confirmation, and an app may ask you to save. The action never forcibly kills a process. The selection clears if the process exits or Windows reuses its PID.

## Stress tests

Save your work, check cooling and verify the temperature limits against your hardware specifications. Start with a short, supervised run. If a temperature is unavailable, the corresponding thermal stop cannot work. The optional PawnIO driver installer is bundled in app\sensors\driver for hardware that requires it. SystemPulse never installs it automatically.

STOP cancels a pending start as well as a running test. Verify the selected volume before confirming disk tests. Disk I/O shows totals across drives. The temperature graph identifies the selected drive. When multiple adapters prevent a unique sensor match, the GPU temperature is marked unavailable.

RAM and storage tests require a complete verification pass. The report shows how much data was verified. An older report without these counters cannot confirm coverage. When the timer ends, a pending check has up to 1.5 seconds to finish.

A mini-report appears above the charts when a run ends. You can reopen it in Reports and export it as PDF, HTML, CSV or JSON. The peak and limit are shown in °C. Peaks are calculated from all monitored readings, including those between report samples.

- **Stable in this test** means the interval finished with no detected errors and all required monitored temperatures stayed more than 5 °C below their limits.
- **Close to a temperature limit** means at least one monitored peak was within 5 °C of its threshold.
- **Checks passed with limited data** means the workload finished without verification errors, but at least one required temperature was unavailable during part or all of the run.
- A temperature stop, storage warning or verification mismatch needs investigation. The report suggests what to check next.
- **Inconclusive** covers short or interrupted runs, unavailable resources and sensor or worker timeouts.

A single successful interval cannot certify overall computer health. For a useful comparison, repeat the same workload with the same duration, settings and cooling conditions.

## Window, monitoring and temperature limits

Minimize to the taskbar by default. To use the tray, enable Minimize to tray in Settings and save. Click the tray icon once or choose Open from its menu. The live polling target is 500 ms. Older 1–3 second presets migrate to 500 ms. Slower presets are preserved. Hardware response times vary. History writes are independent. If a previously working CPU thermometer disappears from three consecutive replies the app reopens the helper. Losing a monitored sensor stops the test. After a run, click Last test to review its charts or Show live to return.

**Raising limits is very dangerous.** A delayed stop may cause overheating, permanent damage or data loss. Confirm specifications for your hardware. Without readings, automatic stop on that temperature is unavailable. Stop the test, then open Settings → Edit temperature limits. Defaults are 85 °C for CPU, 80 °C for GPU and 55 °C for drives. Acknowledge the risk and choose Save limits. This updates alerts and ceilings for new tests. You can lower the thresholds for an individual run. No firmware or hardware protection settings change.
