package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class ExactArisCameraPickTest {
    @Test fun observedArisCameraRawIdMayUseItsOwnCaseInsensitivePrefixOrNoPrefix() {
        for (name in listOf("Aris_Original_Exs_Cam","Exs_Cam","ARIS_ORIGINAL_EXS_CAM")) {
            assertTrue(isKnownLocalArisCameraPick("aris_original","CHINA/73",name,false))
        }
    }

    @Test fun doesNotMatchTheBattleActorTakeAnotherOwnerOrAnExtendedName() {
        for (name in listOf("Aris_Original_Exs","Aris_Original_Exs_Cam2","Other_Exs_Cam","Aris_Original_Exs_Cam_Small","EX 镜头片段")) {
            assertFalse(isKnownLocalArisCameraPick("aris_original","CHINA/73",name,false))
        }
        assertFalse(isKnownLocalArisCameraPick("fuuka_original","CHINA/73","Fuuka_Original_Exs_Cam",false))
    }

    @Test fun exactLocalCatalogCannotHideAnImportAnotherRegionOrAnotherVersion() {
        for (origin in listOf("JAPAN/73","CHINA/74","CHINA/73-alt","外部 GLB")) {
            assertFalse(isKnownLocalArisCameraPick("aris_original",origin,"Aris_Original_Exs_Cam",false))
        }
        assertFalse(isKnownLocalArisCameraPick("aris_original","CHINA/73","Aris_Original_Exs_Cam",true))
    }
}
