"""Run against a disposable realms.MinecraftTest serve fixture, never a player realm."""
import os
from playwright.sync_api import sync_playwright

with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv("REALMS_CHROME"))
    page = browser.new_page(locale="en-AU", viewport={"width":1220,"height":760})
    errors = []
    page.on("pageerror",lambda e:errors.append(str(e)))
    page.route("**/*",lambda r:r.continue_() if r.request.url.startswith("http://localhost:21937/") else r.abort())
    base = "http://localhost:21937"
    page.goto(base+"/login")
    assert "Planet: Overworld" in page.locator("body").inner_text()
    page.fill("[name=username]","admin")
    page.fill("[name=password]","1234")
    page.get_by_text("Sign in",exact=True).click()
    page.locator("dialog[open]").get_by_text("Explore map").click()
    for label,src in [("Carto","realms-planet"),("Satellite","journeymap"),("Hybrid","minecraft-hybrid")]:
        page.get_by_text(label,exact=True).first.click()
        assert "background="+src in page.locator("#edit").get_attribute("href")
    page.goto(base+"/edit/#map=19/-0.00002/0.00004",wait_until="domcontentloaded")
    page.wait_for_function("window.context && context.mode()?.id==='browse' && context.editableDataEnabled()")
    for pane in ["background","map-data"]:
        button = page.locator("[data-pane="+pane+"]")
        button.click()
        page.locator(".map-pane.shown."+pane+"-pane").wait_for()
        if pane=="background":
            for label,layer in [("Carto","realms-planet"),("Hybrid","minecraft-hybrid"),("Satellite","journeymap")]:
                page.locator(".layer-background-list label").filter(has_text=label).first.click()
                page.wait_for_function("id=>context.background().baseLayerSource().id===id",arg=layer,timeout=5000)
        button.click()
    for layer in ["realms-planet","minecraft-hybrid","journeymap"]:
        page.locator("[data-source="+layer+"]").click()
        assert page.evaluate("context.background().baseLayerSource().id")==layer
    page.keyboard.press("2")
    for x,y in [(520,320),(670,350),(810,300)]:
        page.mouse.move(x,y,steps=4)
        page.mouse.click(x,y)
    page.keyboard.press("Enter")
    page.wait_for_function("context.mode().id==='select'")
    page.mouse.move(810,300)
    page.wait_for_timeout(500)
    page.mouse.click(810,300,button="right")
    page.locator(".edit-menu-item-continue").click()
    page.wait_for_function("context.mode().id==='draw-line'")
    page.mouse.move(970,280,steps=6)
    page.mouse.click(970,280)
    page.keyboard.press("Enter")
    page.wait_for_function("context.mode().id==='select'")
    page.evaluate("""()=>{
        const road=context.entity('w-1'),end=road.nodes.at(-1);
        const n=new iD.osmNode({loc:[0.0008,0.0003]});
        const w=new iD.osmWay({nodes:[end,n.id],tags:{highway:'residential'}});
        context.perform(iD.actionChangeTags(road.id,w.tags),iD.actionAddEntity(n),iD.actionAddEntity(w),'two roads');
        context.enter(iD.modeSelect(context,[road.id,w.id]));
    }""")
    page.locator("[data-operation=Merge]").click()
    assert page.evaluate("context.selectedIDs().map(id=>context.entity(id).nodes.length)")==[5]
    page.keyboard.press("Escape")
    page.locator("button.save").first.click()
    page.locator("textarea:visible").first.fill("Road connection test")
    with page.expect_response("**/changeset/*/upload") as upload:
        page.locator("button.action").filter(has_text="Upload").first.click()
    assert upload.value.status==200
    page.wait_for_function("!context.history().hasChanges()")
    page.reload(wait_until="domcontentloaded")
    page.wait_for_function("""window.context && context.mode()?.id==='browse' &&
        context.history().intersects(context.map().extent()).some(e=>e.tags.highway==='residential' && e.nodes.length===5)""")
    assert not errors,errors
    browser.close()
    print("Backgrounds, layers, continue, join, upload and reload passed")
