package dev.myvault.feature.gallery

import androidx.paging.testing.ErrorRecovery
import androidx.paging.testing.asSnapshot
import dev.myvault.data.media.FakeExportGateway
import dev.myvault.data.media.FakeMediaLibrary
import dev.myvault.data.media.InMemoryMediaRepository
import dev.myvault.data.media.TestDeleter
import dev.myvault.data.media.media
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModelTest {
    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val library = FakeMediaLibrary()
    private val orders = GalleryOrderStore()
    private val deletion = TestDeleter()

    private fun viewModel(zone: ZoneId = ZoneOffset.UTC) =
        GalleryViewModel(library, orders, deletion.deleter, FakeExportGateway()) {
            zone
        }

    private fun scoped(scope: MediaScope) =
        GalleryViewModel(
            library,
            orders,
            deletion.deleter,
            FakeExportGateway(),
            scope,
            io = main.dispatcher,
        ) { ZoneOffset.UTC }

    private fun seedFolders() {
        library.folders.put("f-trip", "Viagem")
        library.folders.put("f-docs", "Docs")
        library.repository.put(media("t1", at("2026-12-10T10:00:00Z"), folderId = "f-trip"))
        library.repository.put(media("t2", at("2026-11-10T10:00:00Z"), MediaKind.VIDEO, folderId = "f-trip"))
        library.repository.put(media("d1", at("2026-12-11T10:00:00Z"), folderId = "f-docs"))
        library.repository.put(media("u1", at("2026-12-12T10:00:00Z")))
        library.repository.put(media("u2", at("2026-10-12T10:00:00Z")))
    }

    private fun at(text: String): Instant = Instant.parse(text)

    private fun seedTwoMonths() {
        library.repository.put(media("d1", at("2026-12-18T10:00:00Z")))
        library.repository.put(media("d2", at("2026-12-05T10:00:00Z"), MediaKind.VIDEO, durationMs = 5_000))
        library.repository.put(media("d3", at("2026-12-01T00:00:00Z")))
        library.repository.put(media("n1", at("2026-11-30T23:59:59Z")))
        library.repository.put(media("n2", at("2026-11-02T08:00:00Z")))
    }

    private fun List<GalleryEntry>.shape(): List<String> =
        map {
            when (it) {
                is GalleryEntry.MonthHeader -> "[${it.month}]"
                is GalleryEntry.Media -> it.media.id
            }
        }

    @Test
    fun monthHeadersSeparateTheItems() =
        runTest {
            seedTwoMonths()

            val entries = viewModel().entries.asSnapshot()

            assertEquals(listOf("[2026-12]", "d1", "d2", "d3", "[2026-11]", "n1", "n2"), entries.shape())
            assertEquals(entries.size, entries.map { it.key }.toSet().size)
            val header = entries.first() as GalleryEntry.MonthHeader
            assertEquals(YearMonth.of(2026, 12), header.month)
            assertEquals("NEWEST_FIRST:month:2026-12", header.key)
            assertEquals("NEWEST_FIRST:d1", entries[1].key)
            assertEquals(5_000L, (entries[2] as GalleryEntry.Media).media.durationMs)
        }

    @Test
    fun monthsFollowTheDeviceZone() =
        runTest {
            seedTwoMonths()

            // 2026-12-01T00:00Z is still November in São Paulo.
            val entries = viewModel(ZoneId.of("America/Sao_Paulo")).entries.asSnapshot()

            assertEquals(listOf("[2026-12]", "d1", "d2", "[2026-11]", "d3", "n1", "n2"), entries.shape())
        }

    @Test
    fun togglingTheOrderReversesTheListWithItsOwnKeys() =
        runTest {
            seedTwoMonths()
            val viewModel = viewModel()
            val newest = viewModel.entries.asSnapshot()

            viewModel.toggleOrder()
            val oldest = viewModel.entries.asSnapshot()

            assertEquals(SortOrder.OLDEST_FIRST, viewModel.order.value)
            assertEquals(listOf("[2026-11]", "n2", "n1", "[2026-12]", "d3", "d2", "d1"), oldest.shape())
            assertTrue(
                "no key shared across orders",
                newest.map { it.key }.intersect(oldest.map { it.key }.toSet()).isEmpty(),
            )
        }

    @Test
    fun theOrderIsApplicationScoped() =
        runTest {
            seedTwoMonths()
            viewModel().toggleOrder()

            val another = viewModel()

            assertEquals(SortOrder.OLDEST_FIRST, another.order.value)
            assertEquals(
                "[2026-11]",
                another.entries
                    .asSnapshot()
                    .shape()
                    .first(),
            )
        }

    @Test
    fun aCommittedChangeRefreshesTheList() =
        runTest {
            seedTwoMonths()
            val viewModel = viewModel()
            assertEquals(5, viewModel.entries.asSnapshot().count { it is GalleryEntry.Media })

            library.repository.put(media("new", at("2027-01-02T10:00:00Z")))
            library.repository.remove("n2")
            library.changes.emit(Unit)
            advanceUntilIdle()

            val entries = viewModel.entries.asSnapshot()
            assertEquals(listOf("[2027-01]", "new", "[2026-12]", "d1", "d2", "d3", "[2026-11]", "n1"), entries.shape())
        }

    @Test
    fun lockedTheSourceErrorsWithoutReading() =
        runTest {
            seedTwoMonths()
            library.lock()

            val entries = viewModel().entries.asSnapshot(onError = { ErrorRecovery.RETURN_CURRENT_SNAPSHOT })

            assertTrue(entries.isEmpty())
            assertEquals(0, library.accesses)
            assertEquals(0, library.repository.pageQueries.get())
        }

    @Test
    fun eachSessionGetsANewPagerOverItsOwnDatabase() =
        runTest {
            seedTwoMonths()
            val viewModel = viewModel()
            assertEquals(7, viewModel.entries.asSnapshot().size)

            library.lock()
            val other = InMemoryMediaRepository().apply { put(media("x", at("2026-10-10T10:00:00Z"))) }
            library.repository = other
            library.unlock()
            advanceUntilIdle()

            assertEquals(listOf("[2026-10]", "x"), viewModel.entries.asSnapshot().shape())
        }

    @Test
    fun scrollingLoadsLaterPagesOnDemand() =
        runTest {
            repeat(300) { index ->
                library.repository.put(
                    media(
                        "m%03d".format(index),
                        at("2026-12-18T00:00:00Z").minusSeconds(index * 3_600L),
                    ),
                )
            }
            val viewModel = viewModel()

            val first = viewModel.entries.asSnapshot()
            val firstQueries = library.repository.pageQueries.get()
            val scrolled = viewModel.entries.asSnapshot { scrollTo(index = 150) }

            assertTrue("initial ${first.size}", first.count { it is GalleryEntry.Media } <= 80)
            assertTrue(scrolled.count { it is GalleryEntry.Media } > 150)
            assertTrue(library.repository.pageQueries.get() > firstQueries)
            val ids = scrolled.filterIsInstance<GalleryEntry.Media>().map { it.media.id }
            assertEquals(ids.size, ids.toSet().size)
        }

    @Test
    fun aFolderScopeListsOnlyItsItemsWithTheSharedOrderAndHeaders() =
        runTest {
            seedFolders()
            val folder = scoped(MediaScope.InFolder("f-trip"))

            assertEquals(listOf("[2026-12]", "t1", "[2026-11]", "t2"), folder.entries.asSnapshot().shape())
            folder.toggleOrder()
            assertEquals(listOf("[2026-11]", "t2", "[2026-12]", "t1"), folder.entries.asSnapshot().shape())
            assertEquals(SortOrder.OLDEST_FIRST, viewModel().order.value)
        }

    @Test
    fun theUnfiledScopeListsItemsWithoutAFolder() =
        runTest {
            seedFolders()
            val unfiled = scoped(MediaScope.Unfiled)

            assertEquals(listOf("[2026-12]", "u1", "[2026-10]", "u2"), unfiled.entries.asSnapshot().shape())
            assertEquals(ScopeHeader(null, 2), unfiled.header.value)
        }

    @Test
    fun theHeaderHasTheFolderAndItsCountAndFollowsChanges() =
        runTest {
            seedFolders()
            val folder = scoped(MediaScope.InFolder("f-trip"))
            assertEquals(
                "Viagem",
                folder.header.value.folder
                    ?.name
                    ?.value,
            )
            assertEquals(2, folder.header.value.count)
            assertFalse(
                folder.header.value
                    .toString()
                    .contains("Viagem"),
            )

            library.repository.move(listOf("u1"), "f-trip")
            assertEquals(3, folder.header.value.count)
            library.folders.rename(
                "f-trip",
                dev.myvault.domain.model.FolderName
                    .fromTrusted("Férias"),
            )
            assertEquals(
                "Férias",
                folder.header.value.folder
                    ?.name
                    ?.value,
            )

            library.folders.delete("f-trip")
            assertTrue(folder.header.value.gone)
            assertEquals(ScopeHeader(), viewModel().header.value)
        }

    @Test
    fun longPressSelectsTapTogglesAndTheLastDeselectLeavesSelection() =
        runTest {
            seedFolders()
            val viewModel = viewModel()

            viewModel.startSelection("u1")
            viewModel.toggle("t1")
            viewModel.startSelection("t1")
            assertEquals(setOf("u1", "t1"), viewModel.selection.value)
            viewModel.toggle("u1")
            viewModel.toggle("t1")
            assertTrue(viewModel.selection.value.isEmpty())

            viewModel.startSelection("d1")
            viewModel.clearSelection()
            assertTrue(viewModel.selection.value.isEmpty())
        }

    @Test
    fun movingTheSelectionClearsItAndRefreshesTheFolder() =
        runTest {
            seedFolders()
            val viewModel = scoped(MediaScope.InFolder("f-trip"))
            assertEquals(2, viewModel.entries.asSnapshot().count { it is GalleryEntry.Media })

            viewModel.startSelection("t1")
            viewModel.toggle("t2")
            viewModel.moveSelection()
            assertEquals(setOf("t1", "t2"), viewModel.mover.pending.value)
            viewModel.mover.moveTo(checkNotNull(library.folders.get("f-docs")))
            advanceUntilIdle()

            assertTrue(viewModel.selection.value.isEmpty())
            assertEquals(listOf(setOf("t1", "t2") to "f-docs"), library.repository.moves)
            assertTrue(viewModel.entries.asSnapshot().none { it is GalleryEntry.Media })
            assertEquals(0, viewModel.header.value.count)
        }

    @Test
    fun lockClearsTheSelectionAndTheSheet() =
        runTest {
            seedFolders()
            val viewModel = viewModel()
            viewModel.startSelection("u1")
            viewModel.moveSelection()

            library.lock()

            assertTrue(viewModel.selection.value.isEmpty())
            assertEquals(null, viewModel.mover.pending.value)
        }
}
