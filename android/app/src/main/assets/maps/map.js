'use strict';
const map=L.map('map',{zoomControl:true,attributionControl:true,preferCanvas:true});
map.attributionControl.setPrefix(false);
const routes=L.featureGroup().addTo(map);
const tiles=L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{minZoom:0,maxZoom:19,noWrap:true,keepBuffer:0,updateWhenIdle:true,attribution:'© OpenStreetMap contributors'});
let tileFailed=false;
tiles.on('tileerror',()=>{tileFailed=true;document.getElementById('status').textContent='Cartografía no disponible aquí. Traza local visible; conecta internet o usa zonas ya vistas.';});
tiles.on('tileload',()=>{if(!tileFailed)document.getElementById('status').textContent='Posiciones GPS guardadas · cartografía internet/caché';});
function fitRoutes(){if(routes.getLayers().length)map.fitBounds(routes.getBounds(),{padding:[24,24],maxZoom:16,animate:false});}
// Android WebView inside a scrolling Compose layout can resolve vh/% to zero
// while innerHeight already contains the measured viewport. Use that real size.
function updateMapSize(){const height=Math.round(window.innerHeight);if(height>0)map.getContainer().style.height=height+'px';map.invalidateSize({pan:false});}
function refreshMap(){updateMapSize();fitRoutes();}
window.addEventListener('resize',updateMapSize);
function showRoutes(segments){routes.clearLayers();segments.forEach(points=>{if(points.length===1)L.circleMarker(points[0],{radius:5,color:'#155d62',fillOpacity:1}).addTo(routes);else if(points.length>1)L.polyline(points,{color:'#155d62',weight:4,opacity:.9,smoothFactor:0}).addTo(routes);});fitRoutes();if(!map.hasLayer(tiles))tiles.addTo(map);document.getElementById('status').textContent='Posiciones GPS guardadas · cartografía internet/caché';requestAnimationFrame(refreshMap);setTimeout(refreshMap,150);}
