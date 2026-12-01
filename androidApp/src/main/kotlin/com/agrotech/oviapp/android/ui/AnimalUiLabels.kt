package com.agrotech.oviapp.android.ui

import com.agrotech.oviapp.android.ui.theme.SexIdentity
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.ReproductiveStatus
import com.agrotech.oviapp.domain.model.Sex

fun LifeStage.uiLabel(): String = when (this) {
    LifeStage.ADULT -> "Adulto"
    LifeStage.LAMB_LACTATING -> "Cría Lactante"
    LifeStage.LAMB_FATTENING -> "Cría en Engorda"
    LifeStage.EWE_REPLACEMENT -> "Recría / Reemplazo"
}

fun ReproductiveStatus.uiLabel(sex: Sex? = null): String = when (this) {
    ReproductiveStatus.EMPTY -> if (sex == Sex.MALE) "Inactivo" else "Vacía"
    ReproductiveStatus.PREGNANT -> "Gestante"
    ReproductiveStatus.LACTATING -> "Lactando"
    ReproductiveStatus.STUD_RAM -> "Semental Activo"
}

fun Sex.uiBadgeLabel(): String {
    val identity = SexIdentity.of(this)
    return "${identity.symbol} ${identity.label}"
}

fun Sex.uiHeaderLabel(): String = when (this) {
    Sex.FEMALE -> "♀ Hembra"
    Sex.MALE -> "♂ Macho (Semental)"
}
