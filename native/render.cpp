// Run inside the bundled Carto style directory. libpq reads the session's PG* environment.
#include <mapnik/mapnik.hpp>
#include <mapnik/map.hpp>
#include <mapnik/load_map.hpp>
#include <mapnik/agg_renderer.hpp>
#include <mapnik/image_util.hpp>
#include <mapnik/datasource_cache.hpp>
#include <mapnik/font_engine_freetype.hpp>
#include <iostream>
#include <cstring>
#include <cstdio>
#include <fcntl.h>
#include <io.h>
#include <stdexcept>

int main() {
    try {
        _setmode(_fileno(stdout), _O_BINARY);
        mapnik::setup();
        mapnik::datasource_cache::instance().register_datasources("../native/mapnik", true);
        mapnik::freetype_engine::register_fonts("../native/fonts", true);
        mapnik::Map map(256,256);
        mapnik::load_map(map,"project.xml",false);
        map.set_buffer_size(128);
        std::cout << "ready\n" << std::flush;
        int z,x,y;
        while (std::cin>>z>>x>>y) {
            if (z<0 || z>19 || x<0 || y<0 || x>=(1<<z) || y>=(1<<z)) return 2;
            constexpr double half=20037508.342789244;
            double width=2*half/(1<<z), left=x*width-half, top=half-y*width;
            // Render aligned groups of four tiles with one set of layer queries.
            const int side=z==0?1:2, size=256*side;
            map.resize(size,size);
            map.zoom_to_box(mapnik::box2d<double>(left,top-width*side,left+width*side,top));
            mapnik::image_rgba8 image(size,size);
            mapnik::agg_renderer<mapnik::image_rgba8> renderer(map,image);
            renderer.apply();
            mapnik::image_rgba8 tile(256,256);
            for(int j=0;j<side;++j) for(int i=0;i<side;++i) {
                for(int row=0;row<256;++row)
                    std::memcpy(tile.bytes()+row*1024,image.bytes()+((256*j+row)*size+i*256)*4,1024);
                auto png=mapnik::save_to_string(tile,"png");
                std::cout << png.size() << '\n';
                std::cout.write(png.data(),png.size());
            }
            std::cout.flush();
        }
    } catch (std::exception const& err) {
        std::cerr<<"Mapnik: "<<err.what()<<std::endl;
        return 1;
    }
}
