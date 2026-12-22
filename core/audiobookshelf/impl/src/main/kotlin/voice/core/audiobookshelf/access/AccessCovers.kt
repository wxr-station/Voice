package voice.core.audiobookshelf.access

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.Options
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import okhttp3.OkHttpClient

/** mirror: [voice.core.audiobookshelf.ServerCovers] asks the image loader for these urls. */
@ContributesIntoSet(AppScope::class, binding = binding<Fetcher.Factory<Uri>>())
@Inject
class AccessCovers(@AccessClient client: OkHttpClient) : Fetcher.Factory<Uri> {

  private val network = OkHttpNetworkFetcherFactory(callFactory = { client })

  override fun create(
    data: Uri,
    options: Options,
    imageLoader: ImageLoader,
  ): Fetcher? {
    if (data.scheme != "https" || !COVER_PATH.containsMatchIn(data.path.orEmpty())) return null
    return network.create(data, options, imageLoader)
  }
}

private val COVER_PATH = Regex("/api/items/[^/]+/cover$")
