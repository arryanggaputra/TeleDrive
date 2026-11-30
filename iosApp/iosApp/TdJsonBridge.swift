import Foundation
import TDLibFramework
import TeleDriveUi

/// TDLib's JSON client (td_json_client.h) behind the Kotlin `TdJsonTransport` interface.
/// TDLib copies request strings before returning, and a result pointer stays valid only until the
/// next call on the same thread, so every result is copied into a Swift string at once.
final class TdJsonBridge: NSObject, TdJsonTransport {

    func createClientId() -> Int32 {
        td_create_client_id()
    }

    func send(clientId: Int32, request: String) {
        request.withCString { td_send(clientId, $0) }
    }

    func receive(timeoutSeconds: Double) -> String? {
        guard let result = td_receive(timeoutSeconds) else { return nil }
        return String(cString: result)
    }

    func execute(request: String) -> String? {
        request.withCString { pointer in
            guard let result = td_execute(pointer) else { return nil }
            return String(cString: result)
        }
    }
}
