package realms;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.Base64;

/** The editor holds a draft until the user confirms settings. */
final class WebsiteLogo extends JPanel {
    private final JLabel preview = new JLabel();
    private final JButton reset = new JButton("Use realm name");
    private final String name;
    private String png;
    private final boolean minecraft;

    WebsiteLogo(PlanetMeta planet) {
        super(new BorderLayout(0,12));
        minecraft=planet.minecraft();
        name=minecraft?"MinecraftStreetMap":planet.name;
        if(minecraft)reset.setText("Restore MinecraftStreetMap");
        png=planet.websiteLogo;
        setBorder(BorderFactory.createEmptyBorder(18,18,18,18));
        add(new JLabel("Website header"),BorderLayout.NORTH);
        preview.putClientProperty("html.disable",Boolean.TRUE);
        preview.setFont(new Font("Segoe UI",Font.BOLD,18));
        preview.setBackground(new Color(223,223,223));
        preview.setOpaque(true);
        preview.setBorder(BorderFactory.createEmptyBorder(10,14,10,14));
        preview.setPreferredSize(new Dimension(460,58));
        JPanel center=new JPanel(new BorderLayout());
        center.add(preview,BorderLayout.NORTH);
        JPanel controls=new JPanel(new FlowLayout(FlowLayout.LEFT,8,10));
        JButton choose=new JButton("Upload logo…");
        choose.addActionListener(e->choose());
        reset.addActionListener(e->{png="";refresh();});
        controls.add(choose);controls.add(reset);
        center.add(controls,BorderLayout.CENTER);
        center.add(new JLabel("PNG or JPEG up to 5 MiB. A transparent PNG works well."),BorderLayout.SOUTH);
        add(center);
        add(new JLabel("Save with OK, then refresh any open map to see your changes."),BorderLayout.SOUTH);
        refresh();
    }

    void apply(PlanetMeta planet){planet.websiteLogo=png;}

    private void refresh(){
        preview.setIcon(null);
        if(!png.isEmpty()){
            try{
                var image=ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(png)));
                if(image==null)throw new IOException();
                double scale=Math.min(240.0/image.getWidth(),34.0/image.getHeight());
                preview.setIcon(new ImageIcon(image.getScaledInstance(Math.max(1,(int)(image.getWidth()*scale)),
                    Math.max(1,(int)(image.getHeight()*scale)),Image.SCALE_SMOOTH)));
            }catch(IOException|IllegalArgumentException e){png="";}
        }
        if(png.isEmpty() && minecraft){
            try{
                var image=ImageIO.read(Dirs.web().resolve("ogf/images/MinecraftStreetMap.png").toFile());
                if(image!=null){
                    int h=image.getHeight();
                    var visible=image.getSubimage(0,h/2-h*9/32,image.getWidth(),h*9/16);
                    preview.setIcon(new ImageIcon(visible.getScaledInstance(-1,36,Image.SCALE_SMOOTH)));
                }
            }catch(IOException ignored){ /* show the product name while assets are unavailable */ }
        }
        preview.setText(preview.getIcon()==null?name:"");
        reset.setEnabled(!png.isEmpty());
    }

    private void choose(){
        JFileChooser picker=new JFileChooser();
        picker.setFileFilter(new FileNameExtensionFilter("PNG or JPEG","png","jpg","jpeg"));
        if(picker.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        try{
            png=encode(picker.getSelectedFile().toPath());
            refresh();
        }catch(IOException|RuntimeException e){
            JOptionPane.showMessageDialog(this,"Could not load that logo. "+e.getMessage(),"Website",JOptionPane.ERROR_MESSAGE);
        }
    }

    // Decode only bounded raster input and store a small, metadata-free image with the realm.
    static String encode(Path path)throws IOException{
        if(!Files.isRegularFile(path)||Files.size(path)>5L*1024*1024)throw new IOException("Choose a file up to 5 MiB.");
        try(var input=ImageIO.createImageInputStream(path.toFile())){
            if(input==null)throw new IOException("Cannot open image.");
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw new IOException("Choose a PNG or JPEG.");
            var reader=readers.next();
            try{
                if(!reader.getFormatName().matches("(?i)png|jpeg|jpg"))throw new IOException("Choose a PNG or JPEG.");
                reader.setInput(input,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<1||h<1||w>8192||h>8192||(long)w*h>20000000)throw new IOException("Choose a smaller image (20 megapixels maximum).");
                double scale=Math.min(1,Math.min(480.0/w,68.0/h));
                var result=new BufferedImage(Math.max(1,(int)Math.round(w*scale)),Math.max(1,(int)Math.round(h*scale)),BufferedImage.TYPE_INT_ARGB);
                var source=reader.read(0);
                Graphics2D g=result.createGraphics();
                try{
                    g.drawImage(source.getScaledInstance(result.getWidth(),result.getHeight(),Image.SCALE_AREA_AVERAGING),0,0,null);
                }finally{g.dispose();}
                var bytes=new ByteArrayOutputStream();
                ImageIO.write(result,"png",bytes);
                return Base64.getEncoder().encodeToString(bytes.toByteArray());
            }finally{reader.dispose();}
        }
    }
}
