package com.rotalex.videostudio.shared

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The studio icon set: genuine Material icons from
 * material-icons-extended (already in the project catalog),
 * named by role so every client uses the same glyph for the
 * same action. Components tint them; nothing is hand-drawn.
 */
object StudioIcons {
    /** Overflow (three vertical dots) for the top app bar menu. */
    val MoreVert: ImageVector = Icons.Filled.MoreVert

    /** Projects destination. */
    val Folder: ImageVector = Icons.Filled.Folder

    /** Accounts destination. */
    val Person: ImageVector = Icons.Filled.Person

    /** Editor destination / play. */
    val PlayArrow: ImageVector = Icons.Filled.PlayArrow

    /** Settings, only inside the overflow menu and settings list. */
    val Settings: ImageVector = Icons.Filled.Settings

    /** Refresh / retry. */
    val Refresh: ImageVector = Icons.Filled.Refresh

    /** Create (FAB and create actions). */
    val Add: ImageVector = Icons.Filled.Add

    /** Zoom out. */
    val Remove: ImageVector = Icons.Filled.Remove

    /** Search field leading icon. */
    val Search: ImageVector = Icons.Filled.Search

    /** Close / dismiss. */
    val Close: ImageVector = Icons.Filled.Close

    /** Back navigation from settings. */
    val ArrowBack: ImageVector = Icons.AutoMirrored.Filled.ArrowBack

    /** Edit menu action. */
    val Edit: ImageVector = Icons.Filled.Edit

    /** Delete menu action. */
    val Delete: ImageVector = Icons.Filled.Delete

    /** Save / selected indicator. */
    val Check: ImageVector = Icons.Filled.Check

    /** Server / link field leading icon. */
    val Link: ImageVector = Icons.Filled.Link

    /** Token field leading icon. */
    val Lock: ImageVector = Icons.Filled.Lock

    /** Pairing code field leading icon. */
    val QrCode: ImageVector = Icons.Filled.QrCode
}
