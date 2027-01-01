package dev.scouterctl

import dev.scouterctl.adapters.collector.decodeRuntimeSettings
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.RuntimeSetting
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import scouter.lang.pack.MapPack

class RuntimeSettingsDecoderTest :
    FunSpec({
        test("hidden text and defaults stay redacted even when the key supports text") {
            val pack = MapPack().apply {
                newList("key").add("hidden")
                newList("value").add("fixture-current")
                newList("default").add("fixture-default")
            }
            decodeRuntimeSettings(listOf(pack), { false }, { true }) shouldBe
                listOf(RuntimeSetting("hidden", null, null, true))
        }

        test("an operational setting rejects a text default even when its current value is valid") {
            val pack = MapPack().apply {
                newList("key").add("port")
                newList("value").add(1L)
                newList("default").add("invalid")
            }
            shouldThrow<OperationFailure> {
                decodeRuntimeSettings(listOf(pack), { true })
            }.code shouldBe ErrorCode.PROTOCOL_ERROR
        }
    })
