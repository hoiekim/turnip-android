package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin

/** What the naming controls do to the clip they name: Name Clips' view model before the save, the clip library after. */
data class ClipNamingActions(
    val add: (String, LabelOrigin) -> Unit,
    val remove: (ClipName) -> Unit,
    val replace: (ClipName, String) -> Unit,
    val setIsMe: (Boolean) -> Unit,
)
