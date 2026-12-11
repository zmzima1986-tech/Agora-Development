package com.newoether.agora.developer
import com.newoether.agora.ui.workspacepanel.*
import java.nio.file.Files
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
fun main() {
    val base = Files.createTempDirectory("agora-smoke-").toFile()
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS $name") }
    fun project() = DeveloperWorkspace(base, DEVELOPER_PREFIX + UUID.randomUUID())
    fun rejected(block: () -> Unit) = check(runCatching(block).isFailure)
    fun archive(name: String, data: String): ByteArray = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { it.putNextEntry(ZipEntry(name)); it.write(data.toByteArray()); it.closeEntry() } }.toByteArray()
    try {
        test("write/read/revision") { val p=project(); val r=p.write("src/Main.kt","Привет","new"); check(p.read("src/Main.kt").text=="Привет"); check(p.read("src/Main.kt").revision==r); check(p.list("")==listOf("src/")) }
        test("reject stale write") { val p=project(); val r=p.write("a","one","new"); p.write("a","two",r); rejected { p.write("a","three",r) }; check(p.read("a").text=="two") }
        test("path traversal and metadata") { val p=project(); for (s in listOf("../a","/a",".git/config","dir/../../a",".agora-input.zip")) rejected { p.write(s,"x","new") } }
        test("UTF-16 page boundaries") { val p=project(); val s="a".repeat(4095)+"🙂ещё"; p.write("a",s,"new"); val a=p.read("a"); check(a.text+p.read("a",a.next!!).text==s); rejected { p.read("a",4096) } }
        test("ZIP import") { val p=project(); p.importZip(archive("src/a","hello").inputStream()); check(p.read("src/a").text=="hello") }
        test("ZIP traversal rejected") { val p=project(); rejected { p.importZip(archive("../escape","hello").inputStream()) }; check(p.list("").isEmpty()) }
        test("real local process") { val p=project(); p.write("a","hello","new"); check(p.command("pwd",java.io.File("/usr/bin")).endsWith(p.linuxDirectory().name)); check(p.command("sha256sum a",java.io.File("/usr/bin")).startsWith(p.read("a").revision)); rejected { p.command("rm a",java.io.File("/usr/bin")) } }
        test("owner isolation") { val o=WorkspaceOwner("a","p"); val s=WorkspaceSnapshot(o,"A"); check(s.forOwner(o)===s); check(s.forOwner(WorkspaceOwner("b","p"))==null) }
        test("terminal capability") { val t=WorkspaceTerminal(emptyList(),true); check(canSubmitWorkspaceCommand("pwd",t,true)); check(!canSubmitWorkspaceCommand("pwd",t,false)); check(!canSubmitWorkspaceCommand(" ",t,true)) }
        test("output clipping") { val input=List(2000){WorkspaceOutput(WorkspaceOutputKind.STDOUT,"x".repeat(500))}; val r=workspaceOutputWindow(input); check(r.entries.size<=400 && r.entries.sumOf{it.text.length}<=96000 && r.isTruncated) }
        println("PASS $passed/10 independent JVM smoke tests")
    } finally { base.deleteRecursively() }
}
