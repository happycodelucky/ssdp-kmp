---
title: Fetching UPnP descriptions
---

# Fetching UPnP descriptions

SSDP advertisements carry only a `LOCATION` URL. Call `client.description(device)` (or `client.description(usn)`) to fetch and parse that device's UPnP XML description into a `DeviceDescription` tree (friendly name, manufacturer, model, UDN, services, and icons).

- **Lazy and cached:** XML is fetched only when requested, cached by `USN`, and evicted when the device leaves the registry (or parked per network on LAN switches).
- **Coalesced:** concurrent `description()` calls for the same `USN` share one HTTP GET.
- **Refresh:** pass `refresh = true` to bypass the cache; a failed refresh preserves any previously cached description for the same `LOCATION`.

=== "Kotlin"

    ```kotlin
    import com.happycodelucky.kotlinresult.Result // not kotlin.Result
    import com.happycodelucky.ssdp.DescriptionException

    client.description(device)
        .onSuccess { description ->
            println("${description.device.friendlyName} (${description.device.manufacturer})")
        }
        .onFailure { error ->
            when (error as? DescriptionException) {
                is DescriptionException.NotFound -> showUnknown()
                is DescriptionException.FetchFailed -> retryLater(error.statusCode)
                is DescriptionException.ParseFailed -> log(error.message)
                null -> throw error
            }
        }
    ```

=== "Swift"

    ```swift
    do {
        let description: DeviceDescription = try await client.description(device: device).get()
        show(description.device.friendlyName)
    } catch let error as DescriptionException {
        switch onEnum(of: error) {
        case .notFound: showUnknown()
        case .fetchFailed(let failed): retryLater(failed.statusCode)
        case .parseFailed(let parsed): log(parsed.message)
        }
    }
    ```

For synchronous UI reads without triggering a fetch, call `client.cachedDescription(device)` (returns `DeviceDescription?`).
