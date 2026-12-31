package com.rotalex.videostudio.core.engine.cli2

/**
 * The factory command catalog: every command the CLI, TUI palette, MCP
 * bridge and completion scripts expose, declared once as data.
 * Groups mirror the factory vision: accounts/projects/videos are the
 * catalog, render/queue is production, schedule/publish/analytics is
 * distribution, config/auth/doctor/completion/batch/mcp is operations.
 */
object FactoryCommands {
    const val VERSION = "0.9.0"
    const val BINARY = "vs"

    // Shared option bundles so list commands behave identically everywhere.
    private fun CommandBuilder.listOpts(defaultSort: String? = null) {
        opt(
            "filter",
            ValueType.STRING,
            "Filter expression, e.g. \"status=ready and views>100\"",
        )
        opt(
            "sort",
            ValueType.STRING,
            "Sort keys, e.g. -createdAt,name",
            default = defaultSort,
        )
        opt("fields", ValueType.STRING, "Comma list of fields to show", multiple = true)
        opt(
            "limit",
            ValueType.INT,
            "Max rows to return",
            default = "50",
            min = 1.0,
            max = 1000.0,
        )
        opt("offset", ValueType.INT, "Rows to skip", default = "0", min = 0.0)
        opt(
            "cursor",
            ValueType.STRING,
            "Pagination cursor from a previous page",
            conflicts = listOf("offset"),
        )
    }

    private fun CommandBuilder.accountOpt(required: Boolean = false) {
        opt(
            "account",
            ValueType.STRING,
            "Account id or slug",
            short = 'a',
            required = required,
            envVar = "VS_ACCOUNT",
            configKey = "account",
        )
    }

    private fun CommandBuilder.tagsOpt() {
        opt("tag", ValueType.TAG, "Tag (repeatable)", multiple = true)
    }

    fun root(): CommandSpec =
        command(BINARY) {
            help = "video-studio factory: deterministic video production from the terminal"
            longHelp = "Manage accounts, projects, videos, presets, renders, " +
                "schedules and analytics. Every command supports --format json " +
                "for scripting and --dry-run for mutating operations."
            example("vs project list --account hazlo-ahora")
            example("vs render enqueue dia-1 --priority high")
            example("vs tui")

            sub("account") {
                help = "Accounts, plans, members and quotas"
                group = "Factory"
                sub("list") {
                    help = "List accounts"
                    listOpts("slug")
                    example("vs account list --format json")
                }
                sub("show") {
                    help = "Show one account"
                    arg("account", help = "Account id or slug")
                }
                sub("create") {
                    help = "Create an account"
                    mutating = true
                    arg("slug", ValueType.SLUG, "Unique slug")
                    opt("name", help = "Display name")
                    opt(
                        "plan",
                        ValueType.ENUM,
                        "Plan",
                        default = "free",
                        choices = listOf("free", "creator", "studio", "unlimited"),
                    )
                    example("vs account create hazlo-ahora --plan creator")
                }
                sub("update") {
                    help = "Rename an account or change its plan"
                    mutating = true
                    arg("account", help = "Account id or slug")
                    opt("name", help = "New display name")
                    opt(
                        "plan",
                        ValueType.ENUM,
                        "New plan",
                        choices = listOf("free", "creator", "studio", "unlimited"),
                    )
                }
                sub("archive") {
                    help = "Archive an account (projects must be archived first)"
                    mutating = true
                    destructive = true
                    arg("account", help = "Account id or slug")
                }
                sub("quota") {
                    help = "Show quota usage against the plan"
                    arg("account", help = "Account id or slug", required = false)
                    example("vs account quota hazlo-ahora")
                }
                sub("member") {
                    help = "Account members and roles"
                    sub("list") {
                        help = "List members"
                        arg("account", help = "Account id or slug")
                        listOpts("email")
                    }
                    sub("invite") {
                        help = "Invite a member by email"
                        mutating = true
                        arg("account", help = "Account id or slug")
                        arg("email", help = "Invitee email")
                        opt(
                            "role",
                            ValueType.ENUM,
                            "Role",
                            default = "editor",
                            choices = listOf("owner", "editor", "viewer"),
                        )
                    }
                    sub("remove") {
                        help = "Remove a member"
                        mutating = true
                        destructive = true
                        arg("account", help = "Account id or slug")
                        arg("email", help = "Member email")
                    }
                }
            }

            sub("project") {
                help = "Projects inside an account"
                group = "Factory"
                aliases = listOf("proj")
                sub("list") {
                    help = "List projects"
                    accountOpt()
                    listOpts("slug")
                    flag("archived", "Include archived projects", negatable = true)
                    example("vs project list -a hazlo-ahora --filter status=active")
                }
                sub("show") {
                    help = "Show one project"
                    arg("project", help = "Project id or slug")
                }
                sub("create") {
                    help = "Create a project"
                    mutating = true
                    arg("slug", ValueType.SLUG, "Unique slug within the account")
                    accountOpt(required = true)
                    opt("name", help = "Display name")
                    opt("description", help = "Description")
                    opt("preset", help = "Default preset slug")
                    tagsOpt()
                    example("vs project create reels -a hazlo-ahora --preset story-arc")
                }
                sub("update") {
                    help = "Update project fields"
                    mutating = true
                    arg("project", help = "Project id or slug")
                    opt("name", help = "New display name")
                    opt("description", help = "New description")
                    opt(
                        "status",
                        ValueType.ENUM,
                        "New status",
                        choices = listOf("active", "paused", "archived"),
                    )
                    opt("preset", help = "Default preset slug")
                    tagsOpt()
                }
                sub("archive") {
                    help = "Archive a project"
                    mutating = true
                    destructive = true
                    arg("project", help = "Project id or slug")
                }
                sub("duplicate") {
                    help = "Duplicate a project with its videos"
                    mutating = true
                    arg("project", help = "Source project id or slug")
                    opt("slug", ValueType.SLUG, "Slug for the copy", required = true)
                }
            }

            sub("video") {
                help = "Videos: drafts, versions, lifecycle"
                group = "Factory"
                aliases = listOf("vid")
                sub("list") {
                    help = "List videos"
                    opt("project", help = "Only this project (id or slug)")
                    accountOpt()
                    listOpts("createdAt")
                    opt(
                        "status",
                        ValueType.ENUM,
                        "Only this status",
                        choices = VideoStatus.entries.map { it.name.lowercase() },
                    )
                    example("vs video list --project reels --status ready")
                }
                sub("show") {
                    help = "Show one video"
                    arg("video", help = "Video id or slug")
                }
                sub("create") {
                    help = "Create a video draft"
                    mutating = true
                    arg("slug", ValueType.SLUG, "Unique slug within the project")
                    opt("project", help = "Project id or slug", required = true)
                    opt("title", help = "Title")
                    opt("preset", help = "Preset slug")
                    opt("template", help = "Template slug")
                    opt("duration", ValueType.DURATION, "Duration", default = "45s")
                    opt(
                        "resolution",
                        ValueType.RESOLUTION,
                        "Resolution",
                        default = "1080x1920",
                    )
                    opt("fps", ValueType.FPS, "Frames per second", default = "30")
                    opt("caption", help = "Caption text")
                    tagsOpt()
                    example("vs video create dia-7 --project reels --preset story-arc --duration 45s")
                }
                sub("update") {
                    help = "Update title, caption, tags or preset"
                    mutating = true
                    arg("video", help = "Video id or slug")
                    opt("title", help = "New title")
                    opt("caption", help = "New caption")
                    opt("preset", help = "New preset slug")
                    tagsOpt()
                }
                sub("duplicate") {
                    help = "Duplicate a video"
                    mutating = true
                    arg("video", help = "Source video id or slug")
                    opt("slug", ValueType.SLUG, "Slug for the copy", required = true)
                }
                sub("transition") {
                    help = "Move a video through its lifecycle"
                    mutating = true
                    arg("video", help = "Video id or slug")
                    arg(
                        "status",
                        ValueType.ENUM,
                        "Target status",
                        choices = VideoStatus.entries.map { it.name.lowercase() },
                    )
                    example("vs video transition dia-7 archived")
                }
                sub("versions") {
                    help = "List version snapshots of a video"
                    arg("video", help = "Video id or slug")
                    listOpts("number")
                }
                sub("snapshot") {
                    help = "Snapshot the current state as a new version"
                    mutating = true
                    arg("video", help = "Video id or slug")
                    opt("note", help = "Version note")
                }
            }

            sub("preset") {
                help = "Render presets (built-in and custom)"
                group = "Factory"
                sub("list") {
                    help = "List presets"
                    listOpts("family,slug")
                    opt("family", help = "Only this family")
                    flag("builtin", "Only built-in presets", negatable = true)
                }
                sub("show") {
                    help = "Show one preset with its parameters"
                    arg("preset", help = "Preset id or slug")
                }
                sub("create") {
                    help = "Create a custom preset, optionally derived"
                    mutating = true
                    arg("slug", ValueType.SLUG, "Unique slug")
                    accountOpt(required = true)
                    opt("name", help = "Display name")
                    opt("family", help = "Family", default = "custom")
                    opt("from", help = "Base preset slug to derive from")
                    opt("param", help = "Parameter key=value (repeatable)", multiple = true)
                    example("vs preset create mi-estilo -a hazlo-ahora --from neon-night --param accent=#FFC300")
                }
            }

            sub("template") {
                help = "Reusable video templates"
                group = "Factory"
                sub("list") {
                    help = "List templates"
                    accountOpt()
                    listOpts("slug")
                }
                sub("create") {
                    help = "Create a template"
                    mutating = true
                    arg("slug", ValueType.SLUG, "Unique slug")
                    accountOpt(required = true)
                    opt("name", help = "Display name")
                    opt("preset", help = "Preset slug", required = true)
                    opt("caption-pattern", help = "Caption with {title} {n} {date}")
                    tagsOpt()
                }
            }

            sub("asset") {
                help = "Media assets (images, audio, fonts)"
                group = "Factory"
                sub("list") {
                    help = "List assets"
                    accountOpt()
                    listOpts("name")
                    opt(
                        "kind",
                        ValueType.ENUM,
                        "Only this kind",
                        choices = listOf("image", "audio", "font", "video", "data"),
                    )
                }
                sub("add") {
                    help = "Register an asset file"
                    mutating = true
                    arg("path", ValueType.PATH, "Path to the file")
                    accountOpt(required = true)
                    opt("size", ValueType.BYTES, "Size (detected when omitted)")
                }
                sub("remove") {
                    help = "Remove an asset"
                    mutating = true
                    destructive = true
                    arg("asset", help = "Asset id or name")
                }
            }

            sub("render") {
                help = "Render queue and jobs"
                group = "Production"
                sub("enqueue") {
                    help = "Queue a video for rendering"
                    mutating = true
                    arg("video", help = "Video id or slug")
                    opt(
                        "priority",
                        ValueType.ENUM,
                        "Queue priority",
                        default = "normal",
                        choices = listOf("low", "normal", "high", "urgent"),
                    )
                    opt(
                        "workers",
                        ValueType.INT,
                        "Parallel workers",
                        default = "2",
                        min = 1.0,
                        max = 16.0,
                    )
                    opt("idempotency-key", help = "Dedupe key for retries")
                    example("vs render enqueue dia-7 --priority high --workers 4")
                }
                sub("list") {
                    help = "List render jobs"
                    accountOpt()
                    listOpts("-priority,queuedAt")
                    opt(
                        "status",
                        ValueType.ENUM,
                        "Only this status",
                        choices = RenderStatus.entries.map { it.name.lowercase() },
                    )
                }
                sub("show") {
                    help = "Show one render job with progress and ETA"
                    arg("render", help = "Render job id")
                }
                sub("cancel") {
                    help = "Cancel a queued or running render"
                    mutating = true
                    destructive = true
                    arg("render", help = "Render job id")
                }
                sub("retry") {
                    help = "Re-queue a failed or cancelled render"
                    mutating = true
                    arg("render", help = "Render job id")
                }
                sub("tick") {
                    help = "Advance the local queue (offline/demo engine)"
                    mutating = true
                    opt(
                        "frames",
                        ValueType.INT,
                        "Frames per worker",
                        default = "300",
                        min = 1.0,
                    )
                    opt(
                        "concurrent",
                        ValueType.INT,
                        "Max concurrent jobs",
                        default = "2",
                        min = 1.0,
                        max = 32.0,
                    )
                }
                sub("watch") {
                    help = "Watch queue progress as a table (one frame with --once)"
                    accountOpt()
                    flag("once", "Print one frame and exit")
                    opt("interval", ValueType.DURATION, "Refresh interval", default = "1s")
                }
            }

            sub("queue") {
                help = "Queue overview"
                group = "Production"
                sub("stats") {
                    help = "Counts by status and priority"
                    accountOpt()
                }
                sub("order") {
                    help = "Show the order queued jobs will run in"
                    accountOpt()
                    listOpts()
                }
            }

            sub("schedule") {
                help = "Publishing calendar"
                group = "Distribution"
                aliases = listOf("sched")
                sub("list") {
                    help = "List scheduled posts"
                    accountOpt()
                    listOpts("date,time")
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Only this platform",
                        choices = CaptionRules.platforms(),
                    )
                    opt("from", ValueType.DATE, "From date (yyyy-mm-dd)")
                    opt("to", ValueType.DATE, "To date (yyyy-mm-dd)")
                }
                sub("add") {
                    help = "Schedule a video for a platform"
                    mutating = true
                    arg("video", help = "Video id or slug")
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform",
                        required = true,
                        choices = CaptionRules.platforms(),
                    )
                    opt("date", ValueType.DATE, "Date (yyyy-mm-dd); or use --cron")
                    opt("time", ValueType.TIME, "Time (HH:MM)", default = "19:00")
                    opt("caption", help = "Caption (defaults to the video caption)")
                    opt(
                        "cron",
                        ValueType.CRON,
                        "Recurring cron instead of a single date",
                        conflicts = listOf("date"),
                    )
                    example("vs schedule add dia-7 --platform instagram --date 2027-01-04 --time 19:00")
                }
                sub("cancel") {
                    help = "Cancel a scheduled post"
                    mutating = true
                    destructive = true
                    arg("entry", help = "Schedule entry id")
                }
                sub("calendar") {
                    help = "Month calendar of scheduled posts"
                    accountOpt()
                    opt("month", help = "Month as yyyy-mm")
                }
            }

            sub("publish") {
                help = "Publish now, validate and fit captions"
                group = "Distribution"
                sub("now") {
                    help = "Publish a ready video immediately"
                    mutating = true
                    destructive = true
                    arg("video", help = "Video id or slug")
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform",
                        required = true,
                        choices = CaptionRules.platforms(),
                    )
                    opt("caption", help = "Caption (defaults to the video caption)")
                    flag("require-approval", "Require approval first", negatable = true)
                }
                sub("check") {
                    help = "Validate a caption against platform rules"
                    arg("caption", help = "Caption text")
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform",
                        default = "instagram",
                        choices = CaptionRules.platforms(),
                    )
                }
                sub("fit") {
                    help = "Trim a caption to a platform limit, keeping hashtags"
                    arg("caption", help = "Caption text")
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform",
                        default = "threads",
                        choices = CaptionRules.platforms(),
                    )
                }
            }

            sub("analytics") {
                help = "Views, engagement and decisions"
                group = "Distribution"
                aliases = listOf("stats")
                sub("summary") {
                    help = "Totals and engagement by platform"
                    accountOpt()
                    opt("from", ValueType.DATE, "From date")
                    opt("to", ValueType.DATE, "To date")
                    opt(
                        "group-by",
                        ValueType.ENUM,
                        "Group by",
                        default = "platform",
                        choices = listOf("platform", "date", "videoId"),
                    )
                }
                sub("videos") {
                    help = "Per-video metrics, best first"
                    accountOpt()
                    listOpts("-views")
                    opt(
                        "metric",
                        ValueType.ENUM,
                        "Ranking metric",
                        default = "views",
                        choices = listOf("views", "likes", "interactions", "engagementRate"),
                    )
                }
                sub("record") {
                    help = "Record a metrics snapshot"
                    mutating = true
                    arg("video", help = "Video id or slug")
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform",
                        default = "instagram",
                        choices = CaptionRules.platforms(),
                    )
                    opt("date", ValueType.DATE, "Date (yyyy-mm-dd)", required = true)
                    opt("views", ValueType.LONG, "Views", default = "0", min = 0.0)
                    opt("likes", ValueType.LONG, "Likes", default = "0", min = 0.0)
                    opt("comments", ValueType.LONG, "Comments", default = "0", min = 0.0)
                    opt("shares", ValueType.LONG, "Shares", default = "0", min = 0.0)
                    opt("saves", ValueType.LONG, "Saves", default = "0", min = 0.0)
                }
                sub("trend") {
                    help = "Views sparkline over time"
                    accountOpt()
                    opt(
                        "days",
                        ValueType.INT,
                        "Days to include",
                        default = "30",
                        min = 1.0,
                        max = 365.0,
                    )
                }
            }

            sub("cache") {
                help = "Render cache"
                group = "Operations"
                sub("stats") { help = "Cache entries and size" }
                sub("clear") {
                    help = "Clear the render cache"
                    mutating = true
                    destructive = true
                    opt("older-than", ValueType.DURATION, "Only entries older than this")
                }
            }

            sub("config") {
                help = "Configuration file, profiles, effective values"
                group = "Operations"
                sub("show") {
                    help = "Show effective configuration (secrets redacted)"
                    flag("sources", "Show where each value came from")
                }
                sub("get") {
                    help = "Get one config value"
                    arg("key", help = "Dotted key, e.g. output.format")
                }
                sub("set") {
                    help = "Set a config value (prints the new file content)"
                    mutating = true
                    arg("key", help = "Dotted key")
                    arg("value", help = "New value")
                }
                sub("unset") {
                    help = "Remove a config value"
                    mutating = true
                    arg("key", help = "Dotted key")
                }
                sub("path") { help = "Print config/data/cache locations" }
                sub("validate") { help = "Validate config keys and types" }
                sub("schema") {
                    help = "List known config keys with defaults"
                    listOpts("key")
                }
            }

            sub("auth") {
                help = "Authentication state"
                group = "Operations"
                sub("status") { help = "Who am I and what role do I have" }
                sub("login") {
                    help = "Store an API token (value via --token or env VS_TOKEN)"
                    mutating = true
                    opt("token", help = "API token", envVar = "VS_TOKEN")
                    accountOpt()
                }
                sub("logout") {
                    help = "Forget the stored token"
                    mutating = true
                    destructive = true
                }
            }

            sub("doctor") {
                help = "Diagnose config, quotas, queue and schedule health"
                group = "Operations"
                accountOpt()
                flag("bundle", "Emit a redacted support bundle as JSON")
                example("vs doctor --bundle --format json")
            }

            sub("completion") {
                help = "Shell completions"
                group = "Operations"
                sub("generate") {
                    help = "Print a completion script for a shell"
                    arg(
                        "shell",
                        ValueType.ENUM,
                        "Shell",
                        choices = listOf("bash", "zsh", "fish", "powershell"),
                    )
                    example("vs completion generate zsh > ~/.zsh/completions/_vs")
                }
                sub("complete") {
                    help = "Dynamic completion backend (used by the scripts)"
                    arg(
                        "words",
                        help = "Words typed so far",
                        required = false,
                        variadic = true,
                    )
                }
            }

            sub("batch") {
                help = "Run scripted command batches"
                group = "Operations"
                sub("run") {
                    help = "Execute a batch script"
                    mutating = true
                    arg("script", ValueType.PATH, "Batch file path, or - for stdin text")
                    opt("var", help = "Variable name=value (repeatable)", multiple = true)
                    flag("continue-on-error", "Keep going after a failed command")
                    opt("checkpoint", ValueType.PATH, "Resume checkpoint file")
                }
                sub("plan") {
                    help = "Parse and list a batch without executing"
                    arg("script", ValueType.PATH, "Batch file path")
                    opt("var", help = "Variable name=value (repeatable)", multiple = true)
                }
            }

            sub("mcp") {
                help = "MCP/skill surface for AI clients"
                group = "Operations"
                sub("tools") {
                    help = "List operations exposed to MCP clients"
                    listOpts("name")
                    flag("mutating", "Only mutating operations", negatable = true)
                }
                sub("describe") {
                    help = "Describe one MCP operation"
                    arg("tool", help = "Operation name, e.g. project.create")
                }
            }

            sub("plugin") {
                help = "Installed plugins and library adapters"
                group = "Operations"
                sub("list") {
                    help = "List adapters and their status"
                    listOpts("name")
                }
            }

            sub("search") {
                help = "Search projects, videos and presets by text"
                group = "Factory"
                arg("query", help = "Search text")
                accountOpt()
                listOpts()
                opt(
                    "kind",
                    ValueType.ENUM,
                    "Restrict to a kind",
                    choices = listOf("project", "video", "preset", "template"),
                )
            }

            sub("export") {
                help = "Export the factory snapshot as JSON"
                group = "Operations"
                accountOpt()
                opt("output", ValueType.PATH, "Output path (stdout when omitted)")
            }

            sub("audit") {
                help = "Audit log of mutations"
                group = "Operations"
                listOpts("-at")
            }

            sub("tui") {
                help = "Open the terminal UI (dashboard, queue, schedule)"
                group = "Operations"
                accountOpt()
                opt(
                    "screen",
                    ValueType.ENUM,
                    "Initial screen",
                    default = "dashboard",
                    choices =
                        listOf(
                            "dashboard",
                            "projects",
                            "videos",
                            "renders",
                            "presets",
                            "schedule",
                            "analytics",
                            "settings",
                        ),
                )
                flag("snapshot", "Render one frame as text and exit (for tests/CI)")
                opt(
                    "width",
                    ValueType.INT,
                    "Frame width with --snapshot",
                    default = "100",
                    min = 40.0,
                    max = 300.0,
                )
                opt(
                    "height",
                    ValueType.INT,
                    "Frame height with --snapshot",
                    default = "30",
                    min = 10.0,
                    max = 100.0,
                )
                example("vs tui --snapshot --screen renders")
            }

            sub("demo") {
                help = "Seed deterministic demo data and show the dashboard"
                group = "Operations"
                mutating = true
            }

            sub("recipe") {
                help = "Content-plan recipes: generate, inspect, apply"
                group = "Factory"
                sub("plan") {
                    help = "Generate a posting plan without applying it"
                    opt("project", help = "Project slug", required = true)
                    opt(
                        "from",
                        ValueType.DATE,
                        "Start date (yyyy-mm-dd)",
                        required = true,
                    )
                    opt(
                        "days",
                        ValueType.INT,
                        "Days to plan",
                        default = "30",
                        min = 1.0,
                        max = 365.0,
                    )
                    opt(
                        "per-day",
                        ValueType.INT,
                        "Posts per day",
                        default = "3",
                        min = 1.0,
                        max = 12.0,
                    )
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform (repeatable)",
                        multiple = true,
                        choices = CaptionRules.platforms(),
                    )
                    opt("preset", help = "Preset slug (repeatable)", multiple = true)
                    opt("topic", help = "Topic (repeatable)", multiple = true)
                    tagsOpt()
                    flag("script", "Emit a batch script instead of the plan")
                    example("vs recipe plan --project reels --from 2027-01-04 --days 30 --per-day 3")
                }
                sub("apply") {
                    help = "Generate and apply a posting plan"
                    mutating = true
                    opt("project", help = "Project slug", required = true)
                    opt(
                        "from",
                        ValueType.DATE,
                        "Start date (yyyy-mm-dd)",
                        required = true,
                    )
                    opt(
                        "days",
                        ValueType.INT,
                        "Days to plan",
                        default = "30",
                        min = 1.0,
                        max = 365.0,
                    )
                    opt(
                        "per-day",
                        ValueType.INT,
                        "Posts per day",
                        default = "3",
                        min = 1.0,
                        max = 12.0,
                    )
                    opt(
                        "platform",
                        ValueType.ENUM,
                        "Platform (repeatable)",
                        multiple = true,
                        choices = CaptionRules.platforms(),
                    )
                    opt("preset", help = "Preset slug (repeatable)", multiple = true)
                    opt("topic", help = "Topic (repeatable)", multiple = true)
                    tagsOpt()
                }
            }

            sub("import") {
                help = "Bulk import from CSV (plan first, then apply)"
                group = "Operations"
                sub("plan") {
                    help = "Validate a CSV import without applying it"
                    arg(
                        "kind",
                        ValueType.ENUM,
                        "What to import",
                        choices = listOf("videos", "projects", "metrics", "schedule"),
                    )
                    arg("file", ValueType.PATH, "CSV file path")
                    accountOpt()
                }
                sub("apply") {
                    help = "Apply a CSV import"
                    mutating = true
                    arg(
                        "kind",
                        ValueType.ENUM,
                        "What to import",
                        choices = listOf("videos", "projects", "metrics", "schedule"),
                    )
                    arg("file", ValueType.PATH, "CSV file path")
                    accountOpt()
                }
            }

            sub("history") {
                help = "Command history and frecency"
                group = "Operations"
                sub("list") {
                    help = "Recent commands"
                    opt("contains", help = "Only commands containing this text")
                    listOpts("-at")
                }
                sub("stats") { help = "History statistics" }
            }

            sub("alias") {
                help = "User command aliases"
                group = "Operations"
                sub("list") {
                    help = "List built-in and configured aliases"
                    listOpts("name")
                }
                sub("check") { help = "Validate alias definitions" }
            }

            sub("version") {
                help = "Print version and build information"
                group = "Operations"
                flag("short", "Print only the version number")
            }
        }
}
