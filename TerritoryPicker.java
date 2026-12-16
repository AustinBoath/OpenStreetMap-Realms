package realms;

import com.sun.net.httpserver.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.swing.*;

final class TerritoryPicker {
    static String show(JFrame parent)throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        String base="/"+UUID.randomUUID()+"/";
        var dialog=new JDialog(parent,"Select a territory",true);
        String[] result={null};
        server.createContext(base,ex->{
            try{
                String route=ex.getRequestURI().getPath().substring(base.length());
                if(route.isEmpty()){send(ex,"text/html",HTML);return;}
                if(route.equals("leaflet.js")||route.equals("leaflet.css")){
                    send(ex,route.endsWith("js")?"application/javascript":"text/css",Files.readString(Dirs.web().resolve("leaflet").resolve(route)));return;
                }
                if(!"POST".equals(ex.getRequestMethod()))throw new IOException("POST required");
                String[] args=new String(ex.getRequestBody().readNBytes(256),StandardCharsets.UTF_8).split(",");
                if(!args[0].matches("OGF|OSM"))throw new IOException("Invalid source");
                if(route.equals("lookup")){
                    double lat=Double.parseDouble(args[1]),lon=Double.parseDouble(args[2]);
                    if(!(Math.abs(lat)<=85.1&&Math.abs(lon)<=180))throw new IOException("Out of bounds");
                    String point=String.format(Locale.ROOT,"%.7f,%.7f",lat,lon);
                    send(ex,"application/json",TerritoryBackup.query(args[0],"is_in("+point+")->.a;rel(pivot.a)[boundary=administrative];out tags bb;"));
                    return;
                }
                if(!args[1].matches("[1-9][0-9]{0,10}"))throw new IOException("Invalid boundary");
                if(route.equals("outline")){
                    send(ex,"application/json",TerritoryBackup.query(args[0],"rel("+args[1]+");out geom;"));return;
                }
                if(route.equals("choose")){
                    send(ex,"text/plain","Selection sent to Realms. Return to the launcher to follow progress.");
                    SwingUtilities.invokeLater(()->{result[0]="BACKUP_"+args[0]+"_"+args[1];dialog.dispose();});
                    return;
                }
                throw new IOException("Unknown request");
            }catch(Exception e){send(ex,"application/json",Json.compact(Map.of("error",e.toString())));}
        });
        URI url=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+base);
        server.start();
        try{
            JButton cancel=new JButton("Cancel");
            cancel.addActionListener(e->dialog.dispose());
            dialog.add(new JLabel("  Choose a boundary in your browser, then click Back up territory.  "),BorderLayout.CENTER);
            dialog.add(cancel,BorderLayout.SOUTH);
            dialog.pack();dialog.setLocationRelativeTo(parent);
            Desktop.getDesktop().browse(url);
            dialog.setVisible(true);
            return result[0];
        }finally{server.stop(0);}
    }
    static void send(HttpExchange ex,String mime,String data)throws IOException{
        byte[] bytes=data.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type",mime+"; charset=utf-8");
        ex.getResponseHeaders().set("Referrer-Policy","strict-origin-when-cross-origin");
        ex.sendResponseHeaders(200,bytes.length);
        try(var out=ex.getResponseBody()){out.write(bytes);}
    }
    static final String HTML="""
    <!doctype html><meta charset="utf-8"><title>Territory backup · OpenStreetMap Realms</title>
    <link rel="stylesheet" href="leaflet.css"><style>
    body{margin:0;font:15px system-ui;color:#fff;background:#1e483d}header{padding:16px;display:flex;gap:14px;align-items:center;flex-wrap:wrap}
    button,select{border:0;border-radius:8px;padding:10px;background:#faf6ea;color:#15382f;font:inherit}
    button{background:#ffc66a;cursor:pointer}button:disabled{opacity:.5}#map{height:calc(100vh - 120px)}#msg{padding:8px 16px}
    </style><header><b>OpenStreetMap Realms</b>
    <select id="source"><option value="OGF">OpenGeoFiction</option><option value="OSM">OpenStreetMap</option></select>
    <select id="choices" disabled></select><button id="save" disabled>Back up territory</button></header>
    <div id="msg"></div><div id="map"></div><script src="leaflet.js"></script><script>
    const $=id=>document.getElementById(id),source=$('source'),choices=$('choices'),save=$('save'),msg=$('msg');
    const map=L.map('map'),outline=L.layerGroup().addTo(map);let tiles,seq=0;
    function clear(){seq++;choices.replaceChildren();choices.disabled=save.disabled=true;outline.clearLayers()}
    source.onchange=()=>{clear();if(tiles)tiles.remove();let ogf=source.value==='OGF';
      map.setView(ogf?[-38.44458,136.73635]:[-34.93,138.6],ogf?9:10);
      tiles=L.tileLayer(ogf?'https://tile.opengeofiction.net/ogf-carto/{z}/{x}/{y}.png':'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
       {maxZoom:18,attribution:ogf?'© OpenGeoFiction contributors':'© OpenStreetMap contributors'}).addTo(map);
      msg.textContent='Click inside a territory to find administrative boundaries.'};
    source.onchange();
    async function query(route,args){let r=await fetch(route,{method:'POST',body:source.value+','+args});
      let data=await r.json();if(data.error||data.remark)throw Error(data.error||data.remark);return data.elements}
    choices.onchange=async()=>{let n=++seq;save.disabled=true;outline.clearLayers();msg.textContent='Loading boundary…';
      try{let [rel]=await query('outline',choices.value);if(n!==seq)return;
      let lines=rel.members.filter(m=>m.geometry&&['','inner','outer'].includes(m.role)).map(m=>m.geometry.filter(Boolean).map(p=>[p.lat,p.lon]));
      if(!lines.length)throw Error('Boundary geometry unavailable');
      let edge=L.polyline(lines,{color:'#c44a20',weight:4}).addTo(outline);map.fitBounds(edge.getBounds(),{padding:[30,30]});
      msg.textContent='Check the orange outline. The local snapshot includes referenced features across the border.';save.disabled=false;
      }catch(e){if(n===seq)msg.textContent=e.message}};
    map.on('click',async e=>{clear();let n=seq;msg.textContent='Finding territories…';
      try{let rows=await query('lookup',e.latlng.wrap().lat+','+e.latlng.wrap().lng);if(n!==seq)return;
      for(let r of rows.sort((a,b)=>Number(b.tags.admin_level)-Number(a.tags.admin_level)))
        choices.add(new Option((r.tags.name||r.tags.ref||'Boundary')+' · '+r.id,r.id));
      if(!rows.length){msg.textContent='No indexed administrative area here. Try another location.';return}
      choices.disabled=false;choices.onchange()}catch(e){if(n===seq)msg.textContent=e.message}});
    save.onclick=async()=>{save.disabled=true;let r=await fetch('choose',{method:'POST',body:source.value+','+choices.value});msg.textContent=await r.text()};
    </script>
    """;
}
