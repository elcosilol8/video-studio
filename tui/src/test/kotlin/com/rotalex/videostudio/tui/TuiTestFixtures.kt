package com.rotalex.videostudio.tui

/** Full snapshot shared by the render, interaction and effect tests. */
internal fun tuiFixtureSnapshot(): TuiSnapshot =
    TuiSnapshot(
        workspaceRoot = "/ws",
        generatedAtEpochMs = 0,
        accounts =
            listOf(
                TuiAccount("a1", "Alpha", "active"),
                TuiAccount("a2", "Beta", "paused"),
            ),
        board =
            TuiBoard(
                accounts = 2,
                scripts = 3,
                currentPackages = 1,
                withoutPackage = listOf("a2"),
                protection = mapOf("gate" to 0, "lint" to 2),
                findings = listOf(TuiFinding("FAIL", "T-x", "broken")),
            ),
        tanda = TuiTanda(upToDate = 1, pending = 2, warnings = listOf("stale")),
        projects =
            listOf(
                TuiProject("demo", "Demo", "a1", cueCount = 3),
                TuiProject("launch", "Launch", "a2"),
            ),
        jobs =
            listOf(
                TuiJob("job-1", "running", "local", "s1"),
                TuiJob("job-2", "done", "colab"),
            ),
        hardware = TuiHardware("Linux", "x86_64", 8, 16.0, listOf("mic")),
        gateAlerts = listOf("T-x — broken"),
        actions =
            listOf(
                TuiAction("board", "View board", true, "video-studio board"),
                TuiAction(
                    "cancel-job",
                    "Cancel selected job",
                    true,
                    "job selected in Jobs · asks to confirm",
                ),
                TuiAction("open-job", "Open selected job", false, "no jobs recorded"),
            ),
    )

/** Connection in the requested state, with a token that must never render. */
internal fun tuiFixtureConnection(connected: Boolean): TuiConnection =
    TuiConnection(
        serverUrl = "http://127.0.0.1:8080",
        token = "secret-token",
        connected = connected,
        message = if (connected) "Connected" else "Server unreachable",
    )
