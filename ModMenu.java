package realms;

import java.awt.*;
import java.nio.file.*;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;

final class ModMenu extends JDialog {
    private final DefaultListModel<Mods.Mod> entries=new DefaultListModel<>();
    private final JList<Mods.Mod> list=new JList<>(entries);
    private final JTextArea detail=area("",6);
    private final JButton toggle=new JButton("Enable"),remove=new JButton("Remove");
    private static final String NOTICE="Third-party mods are community creations. Realms does not review or endorse them. Import only from sources you trust and keep backups of your planets. Enabled overlays are visible to everyone who can view the matching map.";
    private static JTextArea area(String text,int rows){
        JTextArea a=new JTextArea(text,rows,36);
        a.setFont(new Font("Segoe UI",Font.PLAIN,14));a.setLineWrap(true);a.setWrapStyleWord(true);
        a.setEditable(false);a.setOpaque(false);a.setMargin(new Insets(8,10,8,10));return a;
    }
    ModMenu(JFrame owner){
        super(owner,"Mods · OpenStreetMap Realms",true);
        JPanel panel=new JPanel(new BorderLayout(12,12));
        panel.setBackground(new Color(248,245,235));
        panel.setBorder(BorderFactory.createEmptyBorder(18,20,18,20));
        setContentPane(panel);
        JPanel head=new JPanel(new BorderLayout());head.setOpaque(false);
        JLabel title=new JLabel("Your mods");
        title.setFont(new Font("Segoe UI",Font.BOLD,25));
        JButton learn=Launcher.button("Developers · Learn more",new Color(30,72,61),Color.WHITE);
        learn.addActionListener(e->developers());
        head.add(title);head.add(learn,BorderLayout.EAST);
        head.add(area(NOTICE,3),BorderLayout.SOUTH);panel.add(head,BorderLayout.NORTH);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);list.setFixedCellHeight(38);
        list.setFont(new Font("Segoe UI",Font.PLAIN,15));
        list.addListSelectionListener(e->selection());
        JPanel center=new JPanel(new GridLayout(1,2,12,0));center.setOpaque(false);
        center.add(new JScrollPane(list));center.add(new JScrollPane(detail));panel.add(center);
        JPanel bar=new JPanel(new FlowLayout(FlowLayout.LEFT));bar.setOpaque(false);
        JButton install=Launcher.button("Import mod…",new Color(255,198,106),new Color(30,72,61));
        install.addActionListener(e->importMod());
        toggle.addActionListener(e->change(false));remove.addActionListener(e->change(true));
        JButton folder=new JButton("Open mods folder");
        folder.addActionListener(e->{try{Files.createDirectories(Mods.root());Desktop.getDesktop().open(Mods.root().toFile());}catch(Exception ex){error(ex);}});
        JButton done=new JButton("Done");done.addActionListener(e->dispose());
        for(JButton b:new JButton[]{install,toggle,remove,folder,done})bar.add(b);
        panel.add(bar,BorderLayout.SOUTH);
        refresh(null);setSize(805,535);setMinimumSize(new Dimension(690,450));setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }
    void refresh(String id){
        entries.clear();
        for(var m:Mods.list()){
            entries.addElement(m);
            if(m.id().equals(id))list.setSelectedIndex(entries.size()-1);
        }
        if(!entries.isEmpty()&&list.isSelectionEmpty())list.setSelectedIndex(0);
        selection();
    }
    void selection(){
        var m=list.getSelectedValue();
        toggle.setEnabled(m!=null);remove.setEnabled(m!=null);
        toggle.setText(m!=null&&m.enabled()?"Disable":"Enable");
        detail.setText(m==null?"Make Realms your own. Import a mod or open the developer guide to create your first one.":
            m.name()+"  ·  "+m.version()+"\nBy "+m.author()+"\n"+m.id()+"\n\n"+m.description()+"\n\n"+
            (m.header().isEmpty()?"":"Launcher colour · close this menu to apply\n")+
            (m.country().isEmpty()?"":"Country preset · choose New planet\n")+
            (m.overlay()==null?"":"Map layer · reload the viewer\nScope · "+(m.planet().isEmpty()?"all planets":m.planet())));
        detail.setCaretPosition(0);
    }
    void error(Exception e){JOptionPane.showMessageDialog(this,"Could not complete that action. "+e.getMessage(),"Mods",JOptionPane.ERROR_MESSAGE);}
    void change(boolean delete){
        var m=list.getSelectedValue();if(m==null)return;
        try{
            if(delete){
                if(JOptionPane.showConfirmDialog(this,"Remove "+m.name()+"? Your planets will stay intact.","Remove mod",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
                m.remove();
            }else m.enable(!m.enabled());
            refresh(m.id());
        }catch(Exception ex){error(ex);}
    }
    void importMod(){
        JFileChooser chooser=new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Realms mods (.realmsmod, .json, .zip)","realmsmod","json","zip"));
        if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        try{
            var m=Mods.read(chooser.getSelectedFile().toPath());
            String action=Files.exists(m.path())?"Replace the installed mod with this ID?":"Install this mod?";
            if(JOptionPane.showConfirmDialog(this,area(action+"\n"+m.name()+"  ·  "+m.version()+"  ·  "+m.id()+"\nBy "+m.author()+"\n\n"+NOTICE+"\n\nThis mod will start disabled.",12),
                "Third-party mod",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            m.install();refresh(m.id());
        }catch(Exception ex){error(ex);}
    }
    void developers(){
        JDialog guide=new JDialog(this,"Welcome, developers!",true);
        JTextArea text=area("""
            Welcome, developers!

            Tinker with Realms and build the setup YOU want. Make a world for your friends, plot a railway or give your launcher a new colour. All we ask is that you don’t ship anything malicious.

            Start with Sunrise Bay
            Save the starter mod below. Open it in a text editor, change the name and author, and give it a unique id. Import it in Mods, enable it, then close the menu. Choose New planet → Mod · Sunrise Bay and open the map. Look for the survey point in the centre.

            Package format 1
            Use UTF-8 JSON saved as .realmsmod or .json, or a ZIP containing only mod.json. Maximum size is 4 MiB. Required fields are format, id, name, author and version. Use lowercase letters, numbers and hyphens for your id. Reimporting the same id replaces it after confirmation.

            Choose any combination
            • header sets the launcher background. Use a dark #RRGGBB colour. The first enabled theme in id order wins.
            • country creates a new world preset. Set area in km² (10–268000), latitude (−65 to 65), a signed integer seed and terrain (0 mixed, 1 lowlands, 2 mountains, 3 rugged coast).
            • overlay adds a GeoJSON FeatureCollection. Use [longitude, latitude] pairs. Points, lines, polygons and their multi variants are supported. Use properties.name for labels and color for the layer colour. Add planet at the top level with a planet folder id to limit the layer to that planet.

            Reload an open map after changes. Disabling a mod leaves your saved worlds intact. Format 1 accepts data only. Scripts, executables and remote assets are unsupported.

            """+Mods.SAMPLE,26);
        text.setOpaque(true);text.setBackground(new Color(248,245,235));text.setCaretPosition(0);
        guide.add(new JScrollPane(text));
        JButton save=new JButton("Save starter mod…");
        save.addActionListener(e->{
            JFileChooser pick=new JFileChooser();pick.setSelectedFile(new java.io.File("sunrise-bay.realmsmod"));
            if(pick.showSaveDialog(guide)!=JFileChooser.APPROVE_OPTION)return;
            try{Files.writeString(pick.getSelectedFile().toPath(),Mods.SAMPLE,StandardOpenOption.CREATE_NEW);}
            catch(Exception ex){error(ex);}
        });
        guide.add(save,BorderLayout.SOUTH);guide.setSize(660,590);guide.setLocationRelativeTo(this);guide.setVisible(true);
    }
}
