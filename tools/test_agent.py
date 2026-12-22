"""Run from repo root with Playwright and Chromium installed."""
from playwright.sync_api import sync_playwright
from xml.etree import ElementTree as ET

with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    calls = []
    def serve(route):
        req = route.request
        if req.url.endswith('/'):
            return route.fulfill(content_type='text/html',body='<button id="agent_tab">Agent</button>')
        calls.append((req.url,req.post_data))
        route.fulfill(body='<osm version="0.6"/>' if '/map?' in req.url else '42')
    page.route('**/*',serve)
    page.goto('http://localhost/')
    page.evaluate("""() => {
      window.map={getBounds:()=>({getNorth:()=>1,getSouth:()=>0.9,getEast:()=>1,getWest:()=>0.9,toBBoxString:()=> '0.9,0.9,1,1'}),fitBounds(){}};
      const layer={addTo(){return this},remove(){},getBounds(){}};
      window.L={featureGroup:()=>layer,polyline:()=>layer,circleMarker:()=>layer};
    }""")
    page.add_script_tag(path='agent.js')
    page.click('#agent_tab')
    with page.expect_download() as d:
        page.click('text=Download context')
    assert 'Realms agent brief' in d.value.path().read_text()
    def select(xml):
        page.set_input_files('input',dict(name='proposal.osm',mimeType='text/xml',buffer=xml.encode()))
    xml='<osm version="0.6"><node id="-1" lat=".91" lon=".91"/><node id="-2" lat=".92" lon=".92"/><way id="-3"><nd ref="-1"/><nd ref="-2"/><tag k="highway" v="residential"/></way></osm>'
    for bad in [xml.replace('-1','1'),xml.replace('ref="-2"','ref="-5"'),xml.replace('<way','<way action="delete"')]:
        select(bad)
        page.wait_for_selector('section [role=status]:not(:empty)')
        assert page.is_disabled('text=Apply additions')
    select(xml)
    page.wait_for_selector('text=2 nodes')
    assert len(calls)==1
    page.on('dialog',lambda d:d.accept())
    page.click('text=Apply additions')
    page.wait_for_selector('text=Saved in changeset')
    page.wait_for_function("!document.querySelector('input').disabled")
    assert calls[-1][0].endswith('/42/close')
    assert len(ET.fromstring(calls[-2][1]).findall('./create/*[@changeset="42"]'))==3
    browser.close()
