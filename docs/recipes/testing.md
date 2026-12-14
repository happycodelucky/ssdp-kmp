---
title: Testing without a network
---

# Testing without a network

`:ssdp-testing` provides `FakeSsdpClient` and `withFakeSsdpClient` so consumer tests can drive discovery and description fetches deterministically in `commonTest` on every target without opening sockets:

```kotlin
import com.happycodelucky.kotlinresult.Result
import com.happycodelucky.ssdp.DiscoveredDevice
import com.happycodelucky.ssdp.SearchTarget
import com.happycodelucky.ssdp.testing.withFakeSsdpClient
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ScannerViewModelTest {
    @Test
    fun emitsDiscoveredDeviceAndDescription() = runTest {
        withFakeSsdpClient { fake ->
            val vm = ScannerViewModel(fake) // accepts SsdpClient
            val session = fake.search(setOf(SearchTarget.All))

            fake.emitFound(sampleDevice)
            fake.stubDescription(sampleDevice.usn, Result.success(sampleDescription))

            assertEquals(1, vm.devices.value.size)
            assertEquals(setOf(SearchTarget.All), fake.searchingTargets)
            session.close()
        }
    }
}
```

Use `fake.emitUpdated(device)`, `fake.emitRemoved(usn, reason)`, and `fake.clearDevices()` to test updates, expirations, and network changes. Any non-assertion exceptions thrown by registered `SsdpDeviceListener`s are captured in `fake.listenerErrors` (while `AssertionError`s fail the test immediately).
