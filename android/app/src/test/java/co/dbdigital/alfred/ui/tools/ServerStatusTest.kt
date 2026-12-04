package co.dbdigital.alfred.ui.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerStatusTest {
    @Test fun `no address means not set up`() = assertEquals(ServerState.NOT_SET_UP, serverState(null, "t", null))
    @Test fun `no token means not set up`() = assertEquals(ServerState.NOT_SET_UP, serverState("h", null, null))
    @Test fun `blank address or token means not set up`() {
        assertEquals(ServerState.NOT_SET_UP, serverState(" ", "t", true))
        assertEquals(ServerState.NOT_SET_UP, serverState("h", "", true))
    }
    @Test fun `no result yet means checking`() = assertEquals(ServerState.CHECKING, serverState("h", "t", null))
    @Test fun `a good ping means online`() = assertEquals(ServerState.ONLINE, serverState("h", "t", true))
    @Test fun `a failed ping means offline`() = assertEquals(ServerState.OFFLINE, serverState("h", "t", false))
}
