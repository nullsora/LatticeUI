package com.nullsora.latticeui.client.session.scope

import com.nullsora.latticeui.shared.layout.LayoutScope
import net.minecraft.client.multiplayer.resolver.ServerAddress
import java.io.IOException
import java.nio.file.Path
import java.util.Locale

/** Native environment normalization. Dimensions intentionally do not create new scopes. */
object LayoutEnvironment {
    fun singleplayer(worldRoot: Path): LayoutScope {
        val canonical = try { worldRoot.toRealPath().toString() }
        catch (_: IOException) { worldRoot.toAbsolutePath().normalize().toString() }
        return LayoutScope("singleplayer", canonical.replace('\\', '/').let {
            if (System.getProperty("os.name").startsWith("Windows")) it.lowercase(Locale.ROOT) else it
        })
    }
    fun multiplayer(address: String): LayoutScope {
        require(ServerAddress.isValidAddress(address)) { "Invalid multiplayer address" }
        val parsed = ServerAddress.parseString(address)
        val host = parsed.host.lowercase(Locale.ROOT).trimEnd('.')
        require(host.isNotEmpty()) { "Missing multiplayer host" }
        // ServerData supplies an endpoint, not a stable Realm ID. Reused Realm endpoints
        // cannot be distinguished without a separate native integration.
        return LayoutScope("multiplayer", "$host:${parsed.port}")
    }
}
