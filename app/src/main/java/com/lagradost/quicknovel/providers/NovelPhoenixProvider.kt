package com.lagradost.quicknovel.providers
import com.lagradost.quicknovel.R
object NovelPhoenixProvider : NovelFireAPI() {
    override val name = "Novel Phoenix"
    override val mainUrl = "https://novelphoenix.com"
    override val iconId = R.drawable.icon_novelphoenix
    override val sectionUrl = "novel"

    // Si phoenix cae (o su AJAX desaparece), las fichas y los capítulos se
    // reintentan en novelfire.net: misma plataforma y biblioteca.
    override val mirrorUrl = "https://novelfire.net"
    override val mirrorSectionUrl = "book"

    // phoenix sirve el contenido directamente: se prueba primero su propio
    // dominio y solo se cae al espejo como respaldo. Los dominios caídos se
    // saltan solos (disyuntor, compartido con NovelFire).
    override fun chapterContentCandidates(url: String): List<String> =
        aliveCandidates(listOfNotNull(url, mirrorNovelUrl(url)).distinct())
} 
