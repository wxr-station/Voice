package voice.core.audiobookshelf.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.ServerPlace

class DevicePlacesTest {

  private val server = ServerPlace(positionMs = 80_000, updatedAt = at(100))
  private val reader = DevicePlace("KOReader", "Kindle", positionMs = 80_400, at = at(100))
  private val phone =
    DevicePlace("Voice", "Phone", positionMs = 20_000, at = at(50), thisPhone = true)
  private val web = DevicePlace("Abs Web", "Firefox", positionMs = 5_000, at = null)
  private val tablet = DevicePlace("Abs Android", "Tablet", positionMs = 10_000, at = at(70))

  @Test
  fun `the source comes first with the place of the server, then the newest`() {
    assertEquals(
      listOf(reader.copy(isSource = true, positionMs = 80_000), tablet, phone, web),
      places(known = listOf(web, phone, tablet, reader.copy(isSource = true))),
    )
  }

  @Test
  fun `a place this phone sent replaces its old one and the named source`() {
    assertEquals(
      listOf(
        DevicePlace(null, null, 80_000, at(100), thisPhone = true, isSource = true),
        reader,
      ),
      places(known = listOf(reader.copy(isSource = true), phone), fromThisPhone = true),
    )
  }

  @Test
  fun `without the other devices the last session is all there is`() {
    assertEquals(listOf(tablet), places(known = null, session = tablet))
    assertEquals(
      listOf(tablet.copy(isSource = true, positionMs = 80_000)),
      places(known = null, session = tablet, fromSession = true),
    )
  }

  @Test
  fun `a session that set the place shows once, also with a friendlier name`() {
    val session = DevicePlace("Abs Android", "Maker KF123", positionMs = 80_000, at = at(100))
    assertEquals(
      listOf(session.copy(isSource = true), phone),
      places(
        known = listOf(session.copy(device = "Tablet"), phone),
        session = session,
        fromSession = true,
      ),
    )
  }

  private fun places(
    known: List<DevicePlace>?,
    fromThisPhone: Boolean = false,
    session: DevicePlace? = null,
    fromSession: Boolean = false,
  ) = devicePlaces(known, server, fromThisPhone, session, fromSession)

  private fun at(seconds: Long) = Instant.fromEpochSeconds(seconds)
}
