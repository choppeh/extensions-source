import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "LocalComics"
    versionCode = 0
    contentWarning = ContentWarning.MIXED

    source {
        lang = "pt-BR"
        baseUrl {
            custom("http://127.0.0.1:8000")
        }
    }

    deeplink {
        path("/..*")
    }
}
