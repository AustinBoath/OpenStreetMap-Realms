package realms;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** The desktop launcher: create, open, close and manage planets. One window, no terminal. */
final class Launcher extends JFrame {
    private final PlanetManager pm = new PlanetManager();
    private final Map<String, PlanetRuntime> running = new ConcurrentHashMap<>();
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Planet", "Type", "Status", "Address", "Uptime", "Size"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JTable table = new JTable(model);
    private final List<PlanetMeta> rows = new ArrayList<>();
    private final JTextArea details = new JTextArea();
    private final JLabel status = new JLabel(" ");
    private final JLabel sys = new JLabel(" ");
    private final com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();

    private final JTabbedPane library=new JTabbedPane();
    private final Set<String> opening=ConcurrentHashMap.newKeySet();
    private final JButton pin=new JButton("Pin");
    private final JButton migrate=new JButton("Move map to save…");
    private final JButton compress=new JButton("Compress World");
    private final JButton manage=new JButton("Manage ▾");
    private PlanetMeta current(){
        int row=table.getSelectedRow();
        return row>=0&&row<rows.size()?rows.get(row):null;
    }
    private void moveMap(){
        var p=sel();if(p==null||!p.minecraft()||pm.worlds.paths.containsKey(p.id))return;
        var options=pm.list().stream().filter(w->pm.worlds.pending(w.id)).toList();
        if(options.isEmpty()){JOptionPane.showMessageDialog(this,"No unlinked saves found.");return;}
        String name=(String)JOptionPane.showInputDialog(this,"Move "+p.name+" and its backups into which Minecraft save?\nClose Minecraft first. The map will travel with the save, including when shared or deleted.",
            "Move map to save",JOptionPane.QUESTION_MESSAGE,null,options.stream().map(w->w.name).toArray(),null);
        if(name==null||!ensureStopped(p,"move this map"))return;
        var target=options.stream().filter(w->w.name.equals(name)).findFirst().orElseThrow();
        if(opening.contains(target.id)||!opening.add(p.id))return;
        opening.add(target.id);showDetails();
        busy("Checking source and backing up…",()->{
            try{pm.worlds.migrate(pm,p.id,target.id);}
            catch(Exception ex){throw new RuntimeException(ex);}
            finally{opening.remove(p.id);opening.remove(target.id);}
        },()->selectId(target.id));
    }
    private void selectId(String id){
        refresh();
        for(int i=0;i<rows.size();i++)if(rows.get(i).id.equals(id)){
            table.setRowSelectionInterval(i,i);table.scrollRectToVisible(table.getCellRect(i,0,true));return;
        }
    }
    private void compress(){
        var p=sel();if(p==null||!ensureStopped(p,"compact the database"))return;
        var file=pm.dir(p.id).resolve("db/geo.mv.db").toFile();
        long before=file.length();
        if(!opening.add(p.id))return;showDetails();
        busy("Backing up and compacting…",()->{
            try{pm.backup(p.id,"before-compact");WorldLibrary.compact(pm.dir(p.id));}
            catch(Exception ex){throw new RuntimeException(ex);}
            finally{opening.remove(p.id);}
        },()->JOptionPane.showMessageDialog(this,"Database   "+size(before)+" → "+size(file.length())+"\nBackup retained in the backups folder."));
    }
    Launcher() {
        super(Version.NAME);
        Color pine=new Color(30,72,61), cream=new Color(248,245,235);
        Font ui=new Font("Segoe UI",Font.PLAIN,14);
        Path icon=Dirs.web().resolveSibling("realms.png");
        if(Files.isRegularFile(icon)) setIconImage(new ImageIcon(icon.toString()).getImage());
        JPanel north=new JPanel(new BorderLayout());
        JPanel mast=new JPanel(new BorderLayout(16,0));
        mast.setBackground(Mods.header());
        mast.setBorder(BorderFactory.createEmptyBorder(18,22,18,22));
        JLabel title=new JLabel(Version.NAME);
        title.setForeground(cream);
        title.setFont(ui.deriveFont(Font.BOLD,25f));
        if(getIconImage()!=null) title.setIcon(new ImageIcon(getIconImage().getScaledInstance(40,40,Image.SCALE_SMOOTH)));
        title.setIconTextGap(12);
        mast.add(title);
        JPanel actions=new JPanel(new FlowLayout(FlowLayout.RIGHT,12,2));
        actions.setOpaque(false);
        JLabel build=new JLabel(Updater.installed());
        build.setForeground(cream);
        actions.add(build);
        JButton update=button("Check for updates",new Color(255,198,106),pine);
        Updater.attach(this,build,update);
        JButton mods=button("Mods",cream,pine);
        mods.addActionListener(e->{
            new ModMenu(this).setVisible(true);
            mast.setBackground(Mods.header());
        });
        actions.add(mods);
        actions.add(update);
        mast.add(actions,BorderLayout.EAST);
        north.add(mast,BorderLayout.NORTH);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setSize(1250, 725);
        setMinimumSize(new Dimension(1130,550));
        setLocationRelativeTo(null);
        JToolBar tb = new JToolBar();
        tb.setFloatable(false);
        tb.setBackground(cream);
        tb.setBorder(BorderFactory.createEmptyBorder(12,14,12,14));
        tb.setLayout(new FlowLayout(FlowLayout.LEFT,4,0));
        add(tb, "New planet...", e -> newPlanet());
        add(tb, "Open", e -> act(this::openPlanet, true));
        add(tb, "Close", e -> act(this::closePlanet, false));
        add(tb, "Restart", e -> act(this::restartPlanet, false));
        tb.addSeparator();
        add(tb, "Map in browser", e -> browse(""));
        add(tb, "Edit with iD", e -> browse("/edit/"));
        add(tb, "Load OSM file…", e -> loadOsmFile());
        add(tb, "JOSM / API info", e -> browse("/connect"));
        tb.addSeparator();
        JButton more = manage;
        JPopupMenu pop = new JPopupMenu();
        item(pop, "Update Minecraft map…", () -> {
            PlanetMeta selected=sel();
            if(selected==null)return;
            if(!selected.minecraft()){JOptionPane.showMessageDialog(this,"Choose a Minecraft planet first.");return;}
            if(running.containsKey(selected.id)){
                JOptionPane.showMessageDialog(this,"Close this map before updating it.");return;
            }
            MinecraftUpgrade.show(this,pm,selected,this::refresh,null);
        });
        item(pop, "Scan saved Minecraft world…", () -> {
            PlanetMeta selected=sel();
            if(selected==null)return;
            if(!selected.minecraft()){JOptionPane.showMessageDialog(this,"Choose a Minecraft planet first.");return;}
            MinecraftScan.Plan plan;
            try{plan=pm.worlds.paths.containsKey(selected.id)?new MinecraftScan.Plan(MinecraftAnvil.regions(pm.dir(selected.id).getParent()),MinecraftScan.Bounds.ALL):MinecraftScan.choose(this);}catch(Exception ex){error("Save unavailable",ex);return;}
            if(plan!=null && ensureStopped(selected,"scan the world"))MinecraftScan.show(this,pm,selected.id,plan,this::refresh);
        });
        item(pop, "Recover Minecraft map…", () -> {
            PlanetMeta m=sel();
            if(m==null)return;
            if(!m.minecraft()){JOptionPane.showMessageDialog(this,"Choose a Minecraft planet first.");return;}
            if(ensureStopped(m,"recover a copy"))MinecraftRecovery.show(this,pm,m,this::refresh);
        });
        item(pop, "Minecraft setup…", () -> {
            PlanetMeta selected=sel();
            if(selected==null)return;
            if(!selected.minecraft()){JOptionPane.showMessageDialog(this,"Choose a Minecraft planet first.");return;}
            try{
                Path file=pm.dir(selected.id).resolve("journeymap.path");
                if(!Files.exists(file)){
                    if(!ensureStopped(selected,"link JourneyMap"))return;
                    var day=MinecraftSetup.choose(this,null);
                    if(day!=null){MinecraftWorld.link(pm.dir(selected.id),selected,day);playPlanet();}
                }else if(MinecraftSetup.choose(this,Path.of(Files.readString(file)))!=null)playPlanet();
            }catch(Exception ex){error("Could not read the linked JourneyMap folder",ex);}
        });
        item(pop, "Planet settings...", this::settings);
        item(pop, "Website settings...", this::websiteSettings);
        item(pop, "Users...", this::users);
        pop.addSeparator();
        item(pop, "Rename...", this::rename);
        item(pop, "Duplicate", this::duplicate);
        item(pop, "Backup (named snapshot)...", this::backup);
        item(pop, "Restore from backup...", this::restore);
        item(pop, "Open backups folder", this::openBackups);
        pop.addSeparator();
        item(pop, "Reset map data...", this::reset);
        item(pop, "Delete planet...", this::delete);
        pop.addSeparator();
        item(pop, "Show planet folder", this::openFolder);
        more.addActionListener(e -> pop.show(more, 0, more.getHeight()));
        tb.add(more);
        var nav=new JPanel(new BorderLayout());
        library.addTab("Planets",new JPanel());library.addTab("Minecraft worlds",new JPanel());
        library.addChangeListener(e->refresh());
        nav.add(library,BorderLayout.CENTER);
        var actions2=new JPanel(new FlowLayout(FlowLayout.RIGHT,6,2));
        var reload=new JButton("Refresh");
        reload.addActionListener(e->refresh());
        pin.addActionListener(e->{var p=current();if(p!=null)try{pm.worlds.pin(p.id);selectId(p.id);}catch(Exception ex){error("Pin failed",ex);}});
        compress.addActionListener(e->compress());migrate.addActionListener(e->moveMap());
        for(var action:List.of(pin,migrate,compress,reload))actions2.add(action);
        nav.add(actions2,BorderLayout.EAST);
        north.add(nav,BorderLayout.CENTER);north.add(tb,BorderLayout.SOUTH);
        getContentPane().add(north, BorderLayout.NORTH);
        table.setFont(ui);
        table.setShowGrid(false);
        table.setSelectionBackground(new Color(212,232,216));
        table.setSelectionForeground(pine);
        table.setForeground(pine);
        table.setBackground(new Color(255,254,249));
        table.getTableHeader().setFont(ui.deriveFont(Font.BOLD));
        table.getTableHeader().setPreferredSize(new Dimension(0,36));
        table.setIntercellSpacing(new Dimension(10,0));

        table.setRowHeight(40);
        int[] w = {170, 150, 70, 160, 70, 70};
        for (int i = 0; i < w.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.getSelectionModel().addListSelectionListener(e -> showDetails());
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { if (e.getClickCount() == 2) act(Launcher.this::playPlanet, true); }
        });
        details.setEditable(false);
        details.setMargin(new Insets(20,20,20,20));
        details.setBackground(cream);
        details.setForeground(pine);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(table), new JScrollPane(details));
        split.setResizeWeight(0.65);
        split.setDividerLocation(685);
        split.setBorder(BorderFactory.createEmptyBorder(0,14,0,14));
        split.setBackground(cream);
        getContentPane().add(split, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.setBackground(cream);
        sys.setForeground(pine);
        south.setBorder(BorderFactory.createEmptyBorder(12,20,12,20));
        south.add(status, BorderLayout.WEST);
        JPanel info=new JPanel(new FlowLayout(FlowLayout.RIGHT,10,0));
        info.setOpaque(false);
        JButton news=button("What’s new",pine,cream);
        news.addActionListener(e -> ReleaseNotes.show(this));
        info.add(sys);info.add(news);
        south.add(info, BorderLayout.EAST);
        getContentPane().add(south, BorderLayout.SOUTH);

        addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { quit(); } });
        refresh();
        new javax.swing.Timer(1000, e -> tick()).start();
        if (rows.isEmpty()) status.setText("No planets yet - click \"New planet...\" to create your first one.");
    }

    // ------------------------------------------------------------------ small helpers
    private void add(JToolBar tb, String text, ActionListener l) { JButton b = button(text,text.startsWith("New")?new Color(237,177,93):new Color(236,231,215),new Color(28,64,53)); b.addActionListener(l); tb.add(b); }

    static JButton button(String text,Color bg,Color fg){
        JButton b=new JButton(text){
            protected void paintComponent(Graphics g){
                Graphics2D g2=(Graphics2D)g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(getModel().isRollover()?bg.darker():bg);
                g2.fillRoundRect(0,0,getWidth(),getHeight(),14,14);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        b.setContentAreaFilled(false);
        b.setRolloverEnabled(true);
        b.setForeground(fg);
        b.setFont(new Font("Segoe UI",Font.BOLD,13));
        b.setBorder(BorderFactory.createEmptyBorder(9,11,9,11));
        return b;
    }

    private void item(JPopupMenu m, String text, Runnable r) { JMenuItem i = new JMenuItem(text); i.addActionListener(e -> act(r, false)); m.add(i); }

    private void act(Runnable r, boolean needsSelection) { r.run(); }

    private PlanetMeta sel() {
        int i = table.getSelectedRow();
        if (i < 0 || i >= rows.size()) { JOptionPane.showMessageDialog(this, "Select a planet first.", Version.NAME, JOptionPane.INFORMATION_MESSAGE); return null; }
        return rows.get(i);
    }

    private void error(String msg, Throwable t) {
        if (t != null) t.printStackTrace();
        JOptionPane.showMessageDialog(this, msg + (t != null && t.getMessage() != null ? "\n\n" + t.getMessage() : ""), Version.NAME, JOptionPane.ERROR_MESSAGE);
    }

    private void busy(String text, Runnable work, Runnable then) {
        status.setText(text);
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        new SwingWorker<Void, Void>() {
            Throwable err;
            @Override protected Void doInBackground() { try { work.run(); } catch (Throwable t) { err = t; } return null; }
            @Override protected void done() {
                setCursor(Cursor.getDefaultCursor());
                if (err != null) {
                    Throwable c = err.getCause() != null && err instanceof RuntimeException ? err.getCause() : err;
                    if(c instanceof BridgeUpdate.Pause pause){
                        status.setText("Minecraft map stopped");
                        Object[] options=pause.retry?new Object[]{"Check again","Later"}:new Object[]{"OK"};
                        int action=JOptionPane.showOptionDialog(Launcher.this,pause.getMessage(),"Minecraft map paused",
                            JOptionPane.DEFAULT_OPTION,JOptionPane.INFORMATION_MESSAGE,null,options,options[0]);
                        if(pause.retry && action==0){busy(text,work,then);return;}
                    }else if(MinecraftRecovery.damaged(c)&&sel()!=null&&sel().minecraft()){
                        status.setText("Map database unavailable");
                        MinecraftRecovery.failure(Launcher.this,c);
                    }else{status.setText("Failed.");error("That didn't work.", c);}
                }
                else { status.setText("Done."); if (then != null) then.run(); }
                refresh();
            }
        }.execute();
    }

    private void browse(String path) {
        PlanetMeta m = sel();
        if (m == null) return;
        if (!running.containsKey(m.id)) { JOptionPane.showMessageDialog(this, "Open the planet first (it isn't running).", Version.NAME, JOptionPane.INFORMATION_MESSAGE); return; }
        try { Desktop.getDesktop().browse(URI.create(running.get(m.id).browserUrl(path))); } catch (Exception e) { error("Couldn't open your browser. The address is " + running.get(m.id).url() + path, e); }
    }

    /** Load a local .osm export into a Concept planet at the original coordinates. */
    private void loadOsmFile() {
        PlanetMeta m = sel();
        if (m == null) return;
        if (!m.concept()) {
            JOptionPane.showMessageDialog(this,
                "Load OSM file works on Concept Mode planets.\nCreate one with New planet → Concept Mode.",
                Version.NAME, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (!running.containsKey(m.id)) {
            JOptionPane.showMessageDialog(this, "Open the Concept planet first, then Load OSM file.",
                Version.NAME, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Load OSM file");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("OpenStreetMap XML (*.osm)", "osm"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        status.setText("Loading " + file.getName() + "…");
        new SwingWorker<ConceptImport.Result, Void>() {
            @Override protected ConceptImport.Result doInBackground() throws Exception {
                PlanetRuntime rt = running.get(m.id);
                if (rt == null) throw new IllegalStateException("Planet closed while loading.");
                String xml = Files.readString(file.toPath());
                long uid = rt.acc.list().stream().filter(Accounts.User::isAdmin).findFirst()
                    .orElseThrow(() -> new IllegalStateException("No admin user on this planet.")).id();
                return rt.importer.runFile(rt.db, uid, xml, file.getName());
            }
            @Override protected void done() {
                try {
                    ConceptImport.Result r = get();
                    if (r.status() != 200) {
                        Object msg = r.body().get("message");
                        JOptionPane.showMessageDialog(Launcher.this, msg == null ? "Import failed." : msg.toString(),
                            Version.NAME, JOptionPane.WARNING_MESSAGE);
                        status.setText("OSM load failed.");
                        return;
                    }
                    Object added = r.body().get("added");
                    Object bounds = r.body().get("bounds");
                    status.setText("Loaded " + added + " objects from " + file.getName());
                    JOptionPane.showMessageDialog(Launcher.this,
                        (added == null ? "Import finished." : added + " objects loaded from " + file.getName() + ".")
                            + "\nFeatures keep the same lat/lon as the OpenStreetMap export."
                            + (bounds != null && !"0,0,0,0".equals(bounds.toString()) ? "\nBounds: " + bounds : "")
                            + "\n\nOpen the map to view them (switch to OpenStreetMap layer to compare).",
                        Version.NAME, JOptionPane.INFORMATION_MESSAGE);
                } catch (Exception e) {
                    error("Couldn't load that OSM file.", e);
                    status.setText("OSM load failed.");
                }
            }
        }.execute();
    }

    private boolean ensureStopped(PlanetMeta m, String why) {
        if (!running.containsKey(m.id)) return true;
        if (JOptionPane.showConfirmDialog(this, "\"" + m.name + "\" is running. Close it to " + why + "?", Version.NAME, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return false;
        stopNow(m.id);
        return true;
    }

    private void stopNow(String id) { PlanetRuntime rt = running.remove(id); if (rt != null) rt.close(); refresh(); }

    private static String size(long b) { return b > 1 << 30 ? String.format("%.1f GB", b / 1073741824.0) : b > 1 << 20 ? String.format("%.1f MB", b / 1048576.0) : (b / 1024) + " KB"; }

    private static String span(long ms) { long s = ms / 1000; return s >= 3600 ? String.format("%dh %02dm", s / 3600, s % 3600 / 60) : s >= 60 ? String.format("%dm %02ds", s / 60, s % 60) : s + "s"; }

    // ------------------------------------------------------------------ list + details
    private void refresh() {
        String keep = table.getSelectedRow() >= 0 && table.getSelectedRow() < rows.size() ? rows.get(table.getSelectedRow()).id : null;
        rows.clear();
        rows.addAll(pm.list().stream().filter(p->p.minecraft()==(library.getSelectedIndex()==1)).toList());
        model.setRowCount(0);
        for (PlanetMeta p : rows) {
            PlanetRuntime rt = running.get(p.id);
            model.addRow(new Object[]{(pm.worlds.pinned(p.id)?"★ ":"")+p.name, pm.worlds.pending(p.id)?"Minecraft save":p.minecraft()&&!pm.worlds.paths.containsKey(p.id)?"Standalone map":label(p.type), rt != null ? "Running" : pm.worlds.pending(p.id)?"Unopened":"Stopped", rt != null ? rt.url() : "-", rt != null ? span(System.currentTimeMillis() - rt.startedAt) : "-", size(PlanetManager.sizeOf(pm.dir(p.id)))});
        }
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).id.equals(keep)) table.setRowSelectionInterval(i, i);
        if (table.getSelectedRow() < 0 && !rows.isEmpty()) table.setRowSelectionInterval(0, 0);
        showDetails();
    }

    private static String label(String t) { if(t.equals("MINECRAFT"))return "Minecraft"; if(t.equals("concept"))return "Concept Mode"; if(t.startsWith("RANDOM_COUNTRY"))return "Single country"; if(t.startsWith("RANDOM_CONTINENTAL"))return "Continental world"; if(t.startsWith("BACKUP_"))return t.startsWith("BACKUP_OGF")?"OGF backup":"OSM backup"; return t.equals("SANDBOX") ? "Sandbox (endless land)" : t.equals("ENDLESS_OCEAN") ? "Endless ocean" : t.equals("EARTH") ? "Earth (Natural Earth data)" : t; }

    private void showDetails() {
        var entry=current();
        boolean ready=entry!=null&&!pm.worlds.pending(entry.id)&&!opening.contains(entry.id);
        pin.setEnabled(entry!=null);pin.setText(entry!=null&&pm.worlds.pinned(entry.id)?"Unpin":"Pin");
        migrate.setVisible(library.getSelectedIndex()==1);
        migrate.setEnabled(ready&&entry.minecraft()&&!pm.worlds.paths.containsKey(entry.id));
        compress.setEnabled(ready);manage.setEnabled(ready);
        if(entry!=null&&pm.worlds.pending(entry.id)){
            details.setText(entry.name+"\n\nOpen to survey this save for the first time. Close Minecraft first.\n\nIf you already have a standalone map, select it and choose Move map to save first.\n\n"+pm.dir(entry.id).getParent());return;
        }
        int i = table.getSelectedRow();
        if (i < 0 || i >= rows.size()) { details.setText(""); return; }
        PlanetMeta p = rows.get(i);
        PlanetRuntime rt = running.get(p.id);
        StringBuilder b = new StringBuilder();
        b.append(p.name).append("\n\n");
        b.append("Status:   ").append(rt != null ? "Running" : "Stopped").append('\n');
        if (rt != null) b.append("Address:  ").append(rt.url()).append('\n').append("API:      ").append(rt.url()).append("/api\n");
        b.append("Type:     ").append(label(p.type)).append('\n');
        b.append("Access:   ").append(p.accessMode.equals("PRIVATE") ? "Private (login to see anything)" : p.accessMode.equals("PUBLIC") ? "Public (anyone views, login to edit)" : "Open (anyone views and edits, no account)").append('\n');
        b.append("Tiles:    ").append(p.tileUpdate.equals("MINUTE") ? "Updated once a minute" : "Updated instantly after each save").append('\n');
        b.append("Sign-up:  ").append(p.registration.equals("OPEN") ? "Anyone can create an account" : "Administrator creates accounts").append('\n');
        b.append("Engine:   ").append(p.engineVersion).append("   (installed: ").append(Version.ENGINE).append(")\n");
        b.append("Port:     ").append(p.port).append("\nFolder:   ").append(pm.dir(p.id)).append('\n');
        if (rt != null) {
            try { b.append("\nContents: ").append(rt.db.stats()).append('\n'); } catch (Exception ignored) {}
        }
        try { b.append("Backups:  ").append(pm.backups(p.id).size()).append('\n'); } catch (Exception ignored) {}
        b.append("\nMap storage (excludes game files)\n");
        for(String folder:List.of("db","survey","tilecache","backups","logs"))
            b.append(folder).append("    ").append(size(PlanetManager.sizeOf(pm.dir(p.id).resolve(folder)))).append('\n');
        details.setText(b.toString());
        details.setCaretPosition(0);
    }

    private void tick() {
        for (int i = 0; i < rows.size(); i++) {
            PlanetRuntime rt = running.get(rows.get(i).id);
            if (rt != null) model.setValueAt(span(System.currentTimeMillis() - rt.startedAt), i, 4);
        }
        Runtime r = Runtime.getRuntime();
        double cpu = os.getProcessCpuLoad();
        long free = Dirs.home().toFile().getUsableSpace();
        sys.setText(String.format("v%s   |   CPU %s   |   RAM %s of %s   |   Free disk %s%s", Version.APP, cpu < 0 ? "-" : Math.round(cpu * 100) + "%",
            size(r.totalMemory() - r.freeMemory()), size(r.maxMemory()), size(free), free < (1L << 30) ? "  (LOW)" : ""));
        if (free < (1L << 30) && !status.getText().contains("LOW")) status.setText("Warning: less than 1 GB of free disk space - planets may stop saving.");
    }

    // ------------------------------------------------------------------ actions
    private void newPlanet() { newPlanet(false); }

    void newPlanet(boolean minecraft) {
        JTextField name = new JTextField(24), user = new JTextField("admin", 24);
        JPasswordField p1 = new JPasswordField("1234",24), p2 = new JPasswordField("1234",24);
        JComboBox<String> type = new JComboBox<>(new String[]{"Sandbox - endless land, no ocean", "Endless ocean - draw coastlines to make land", "Earth - real land, lakes, rivers, borders and cities (Natural Earth)", "Random world", "OpenGeoFiction Backup / OpenStreetMap", "Concept Mode - Earth with editable OpenStreetMap imports"});
        if(minecraft){library.setSelectedIndex(1);refresh();return;}
        var presets=Mods.list().stream().filter(m->m.enabled()&&!m.country().isEmpty()).toList();
        for(var mod:presets)type.addItem("Mod · "+mod.name());
        JPanel pn = new JPanel(new GridLayout(0, 1, 4, 4));
        pn.add(new JLabel("Planet name")); pn.add(name);
        pn.add(new JLabel("World type")); pn.add(type);
        pn.add(new JLabel("Administrator username (no email needed)")); pn.add(user);
        pn.add(new JLabel("Password")); pn.add(p1);
        pn.add(new JLabel("Confirm password")); pn.add(p2);
        while (true) {
            if (JOptionPane.showConfirmDialog(this, pn, "New planet", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
            if (!new String(p1.getPassword()).equals(new String(p2.getPassword()))) { JOptionPane.showMessageDialog(this, "The passwords don't match.", Version.NAME, JOptionPane.WARNING_MESSAGE); continue; }
            try {
                String chosen = type.getSelectedIndex() == 0 ? "SANDBOX" : type.getSelectedIndex() == 1 ? "ENDLESS_OCEAN" : "EARTH";
                if(type.getSelectedIndex()==3){
                    chosen=WorldDesigner.show(this);
                    if(chosen==null)return;
                }
                if(type.getSelectedIndex()==4){
                    try{chosen=TerritoryPicker.show(this);}catch(Exception ex){error("Could not open territory picker",ex);return;}
                    if(chosen==null)return;
                }
                if(type.getSelectedIndex()==5)chosen="concept";
                if(type.getSelectedIndex()>=6)chosen=presets.get(type.getSelectedIndex()-6).country();
                final String t=chosen;
                String n = name.getText(), u = user.getText(), pw = new String(p1.getPassword());
                Accounts.validateNewAccount(u, pw);
                if (n.isBlank()) throw new IllegalArgumentException("Give the planet a name.");
                library.setSelectedIndex(0);
                busy("Creating \"" + n + "\"...", () -> {
                    try { PlanetMeta created=pm.create(n, t, u, pw, (pct, msg) -> SwingUtilities.invokeLater(() -> status.setText("Generating world... " + pct + "%  -  " + msg)));
                         }
                    catch (Exception e) { throw new RuntimeException(e); }
                }, null);
                return;
            } catch (IllegalArgumentException e) { JOptionPane.showMessageDialog(this, e.getMessage(), Version.NAME, JOptionPane.WARNING_MESSAGE); }
        }
    }

    private void openPlanet() { start(false); }

    private void playPlanet() { start(true); }

    private void start(boolean openBrowser) {
        PlanetMeta m = sel();
        if (m == null) return;
        if (running.containsKey(m.id)) { pm.worlds.opened(m.id);selectId(m.id);if (openBrowser) browse(""); return; }
        if(opening.contains(m.id))return;
        if(pm.worlds.pending(m.id)&&pm.list().stream().anyMatch(w->w.minecraft()&&!pm.worlds.paths.containsKey(w.id))){
            if(JOptionPane.showConfirmDialog(this,"Create a new map for "+m.name+"?\nIf you want to keep edits from a standalone map, cancel and select Move map to save first.","First survey",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        }
        if (m.format > Version.FORMAT) { error("This planet was made by a newer version of " + Version.NAME + " (format " + m.format + "). Update the application to open it.", null); return; }
        if(m.minecraft() && !m.shoreBackup){
            MinecraftUpgrade.show(this,pm,m,this::refresh,()->start(openBrowser));
            return;
        }
        opening.add(m.id);showDetails();
        busy(pm.worlds.pending(m.id)?"Surveying "+m.name+"…":"Opening \"" + m.name + "\"...", () -> {
            try {
                if(pm.worlds.pending(m.id))pm.worlds.initialise(pm,m);
                PlanetMeta meta = pm.prepareToOpen(m.id);      // automatic backup first if the engine version changed
                pm.worlds.refreshMoved(pm,meta);
                PlanetRuntime rt = new PlanetRuntime(meta, pm.dir(m.id));
                rt.start();
                running.put(m.id, rt);pm.worlds.opened(m.id);
            } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new RuntimeException(e); }
            finally{opening.remove(m.id);}
        }, () -> { library.setSelectedIndex(m.minecraft()?1:0);selectId(m.id);if (openBrowser) browse(""); });
    }

    private void closePlanet() {
        PlanetMeta m = sel();
        if (m == null || !running.containsKey(m.id)) return;
        busy("Closing \"" + m.name + "\"...", () -> stopNow(m.id), null);
    }

    private void restartPlanet() {
        PlanetMeta m = sel();
        if (m == null) return;
        if(opening.contains(m.id))return;
        if(!running.containsKey(m.id)){start(false);return;}
        busy("Restarting \"" + m.name + "\"...", () -> {
            try { stopNow(m.id); PlanetMeta meta = pm.get(m.id); PlanetRuntime rt = new PlanetRuntime(meta, pm.dir(m.id)); rt.start(); running.put(m.id, rt);pm.worlds.opened(m.id); }
            catch (Exception e) { throw new RuntimeException(e); }
        }, null);
    }

    private void rename() {
        PlanetMeta m = sel();
        if (m == null) return;
        String n = JOptionPane.showInputDialog(this, "New name:", m.name);
        if (n == null || n.isBlank()) return;
        try { pm.rename(m.id, n); refresh(); } catch (Exception e) { error("Couldn't rename.", e); }
    }

    private void duplicate() {
        PlanetMeta m = sel();
        if (m == null || !ensureStopped(m, "copy it")) return;
        busy("Duplicating...", () -> { try { pm.duplicate(m.id); } catch (Exception e) { throw new RuntimeException(e); } }, null);
    }

    private void backup() {
        PlanetMeta m = sel();
        if (m == null || !ensureStopped(m, "back it up")) return;
        String label = JOptionPane.showInputDialog(this, "Snapshot name (optional):", "");
        if (label == null) return;
        busy("Backing up...", () -> { try { Path z = pm.backup(m.id, label); SwingUtilities.invokeLater(() -> status.setText("Backup saved: " + z.getFileName())); } catch (Exception e) { throw new RuntimeException(e); } }, null);
    }

    private void restore() {
        PlanetMeta m = sel();
        if (m == null || !ensureStopped(m, "restore a backup")) return;
        try {
            List<Path> l = pm.backups(m.id);
            if (l.isEmpty()) { JOptionPane.showMessageDialog(this, "This planet has no backups yet.", Version.NAME, JOptionPane.INFORMATION_MESSAGE); return; }
            Path pick = (Path) JOptionPane.showInputDialog(this, "Restore which snapshot? Current data is backed up first.", "Restore", JOptionPane.PLAIN_MESSAGE, null, l.toArray(), l.get(0));
            if (pick == null) return;
            busy("Restoring...", () -> { try { pm.restore(m.id, pick); } catch (Exception e) { throw new RuntimeException(e); } }, null);
        } catch (Exception e) { error("Couldn't list backups.", e); }
    }

    private boolean typeToConfirm(PlanetMeta m, String what) {
        String t = JOptionPane.showInputDialog(this, what + "\n\nType the planet's name to confirm:\n" + m.name, Version.NAME, JOptionPane.WARNING_MESSAGE);
        return t != null && t.trim().equals(m.name);
    }

    private void reset() {
        PlanetMeta m = sel();
        if (m == null || !ensureStopped(m, "reset it")) return;
        if (!typeToConfirm(m, "RESET erases ALL map data on this planet (accounts are kept). A backup is made first.")) return;
        busy("Resetting...", () -> { try { pm.resetMap(m.id); } catch (Exception e) { throw new RuntimeException(e); } }, null);
    }

    private void delete() {
        PlanetMeta m = sel();
        if (m == null || !ensureStopped(m, "delete it")) return;
        if (!typeToConfirm(m, "DELETE permanently removes this planet, its map data and its backups. This cannot be undone.")) return;
        busy("Deleting...", () -> { try { pm.delete(m.id); } catch (Exception e) { throw new RuntimeException(e); } }, null);
    }

    private void openFolder() { PlanetMeta m = sel(); if (m != null) open(pm.dir(m.id).toFile()); }

    private void openBackups() { PlanetMeta m = sel(); if (m != null) open(pm.dir(m.id).resolve("backups").toFile()); }

    private void open(File f) { try { Desktop.getDesktop().open(f); } catch (Exception e) { error("Couldn't open " + f, e); } }

    private void websiteSettings() {
        PlanetMeta selected=sel();
        if(selected==null)return;
        try{
            PlanetMeta p=pm.get(selected.id);
            WebsiteLogo editor=new WebsiteLogo(p);
            if(JOptionPane.showConfirmDialog(this,editor,"Website · "+p.name,JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
            editor.apply(p);
            p.save(pm.dir(p.id));
            PlanetRuntime active=running.get(p.id);
            if(active!=null)editor.apply(active.meta);
            refresh();
            status.setText("Website saved. Refresh any open map.");
        }catch(Exception e){error("Couldn’t save website settings.",e);}
    }

    private void settings() {
        PlanetMeta m = sel();
        if (m == null || !ensureStopped(m, "change its settings")) return;
        try {
            PlanetMeta p = pm.get(m.id);
            JTextField port = new JTextField(String.valueOf(p.port)), lat = new JTextField(String.valueOf(p.lat)), lon = new JTextField(String.valueOf(p.lon)), zoom = new JTextField(String.valueOf(p.zoom));
            JTextField mem = new JTextField(String.valueOf(p.memoryMb));
            JComboBox<String> access = new JComboBox<>(new String[]{"Private - login required to see anything", "Public - anyone can view, login to edit", "Open - anyone can view and edit, no account"});
            access.setSelectedIndex(p.accessMode.equals("PRIVATE") ? 0 : p.accessMode.equals("PUBLIC") ? 1 : 2);
            JCheckBox reg = new JCheckBox("Let visitors create their own accounts", p.registration.equals("OPEN"));
            JComboBox<String> tiles = new JComboBox<>(new String[]{"Instantly after every save", "Once a minute (lighter on big planets)"});
            tiles.setSelectedIndex(p.tileUpdate.equals("MINUTE") ? 1 : 0);
            JPanel pn = new JPanel(new GridLayout(0, 2, 6, 6));
            JCheckBox autoLogin = new JCheckBox("Automatically sign in from desktop launcher", p.autoLogin);
            pn.add(new JLabel("Access")); pn.add(access); pn.add(new JLabel("Desktop sign-in")); pn.add(autoLogin);
            pn.add(new JLabel("Registration")); pn.add(reg);
            pn.add(new JLabel("Map tile updates")); pn.add(tiles);
            pn.add(new JLabel("Port")); pn.add(port);
            pn.add(new JLabel("Start position: latitude")); pn.add(lat);
            pn.add(new JLabel("Start position: longitude")); pn.add(lon);
            pn.add(new JLabel("Start zoom (0-19)")); pn.add(zoom);
            pn.add(new JLabel("Memory MB (applies on next launch of the app)")); pn.add(mem);
            WebsiteLogo website=new WebsiteLogo(p);
            JTabbedPane tabs=new JTabbedPane();
            tabs.addTab("Planet",pn);
            tabs.addTab("Website",website);
            if (JOptionPane.showConfirmDialog(this, tabs, "Settings - " + p.name, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
            website.apply(p);
            p.autoLogin = autoLogin.isSelected();
            p.accessMode = new String[]{"PRIVATE", "PUBLIC", "OPEN"}[access.getSelectedIndex()];
            p.registration = reg.isSelected() ? "OPEN" : "CLOSED";
            p.tileUpdate = tiles.getSelectedIndex() == 1 ? "MINUTE" : "INSTANT";
            p.port = Integer.parseInt(port.getText().trim());
            if (p.port < 1024 || p.port > 65535) throw new NumberFormatException("Port must be 1024-65535");
            p.lat = Double.parseDouble(lat.getText().trim()); p.lon = Double.parseDouble(lon.getText().trim());
            p.zoom = Math.max(0, Math.min(19, Integer.parseInt(zoom.getText().trim())));
            p.memoryMb = Integer.parseInt(mem.getText().trim());
            p.save(pm.dir(m.id));
            refresh();
        } catch (NumberFormatException e) { error("One of the numbers isn't valid.", e); } catch (Exception e) { error("Couldn't save settings.", e); }
    }

    private void users() {
        PlanetMeta m = sel();
        if (m == null) return;
        try {
            PlanetRuntime rt = running.get(m.id);
            GeoDb db = rt != null ? rt.db : new GeoDb(pm.dir(m.id).resolve("db"));
            try {
                Accounts acc = new Accounts(db);
                while (true) {
                    StringBuilder sb = new StringBuilder();
                    for (Accounts.User u : acc.list()) sb.append(String.format("%-24s %s%n", u.name(), u.role()));
                    JTextArea ta = new JTextArea(sb.toString(), 10, 40);
                    ta.setEditable(false);
                    ta.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
                    int c = JOptionPane.showOptionDialog(this, new JScrollPane(ta), "Users - " + m.name, JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, new String[]{"Add user...", "Change role...", "Done"}, "Done");
                    if (c == 0) {
                        JTextField n = new JTextField(20); JPasswordField pw = new JPasswordField(20);
                        JComboBox<String> role = new JComboBox<>(Accounts.ROLES.toArray(new String[0])); role.setSelectedItem("mapper");
                        JPanel pn = new JPanel(new GridLayout(0, 1, 4, 4));
                        pn.add(new JLabel("Username")); pn.add(n); pn.add(new JLabel("Password")); pn.add(pw); pn.add(new JLabel("Role")); pn.add(role);
                        if (JOptionPane.showConfirmDialog(this, pn, "Add user", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                            try { acc.create(n.getText(), new String(pw.getPassword()), (String) role.getSelectedItem()); } catch (IllegalArgumentException e) { JOptionPane.showMessageDialog(this, e.getMessage()); }
                        }
                    } else if (c == 1) {
                        List<Accounts.User> us = acc.list();
                        Accounts.User pick = (Accounts.User) JOptionPane.showInputDialog(this, "Which user?", "Change role", JOptionPane.PLAIN_MESSAGE, null, us.toArray(), us.get(0));
                        if (pick != null) {
                            String r = (String) JOptionPane.showInputDialog(this, "New role for " + pick.name() + ":", "Change role", JOptionPane.PLAIN_MESSAGE, null, Accounts.ROLES.toArray(), pick.role());
                            if (r != null) acc.setRole(pick.id(), r);
                        }
                    } else break;
                }
            } finally { if (rt == null) db.close(); }
        } catch (Exception e) { error("Couldn't manage users.", e); }
    }

    private void quit() {
        if(!opening.isEmpty()){status.setText("Wait for the map operation to finish before closing.");return;}
        if(Updater.installing.get()){
            status.setText("Finishing your update. Please wait before closing Realms.");
            return;
        }
        if (!running.isEmpty() && JOptionPane.showConfirmDialog(this, running.size() + " planet(s) are running. Close them and exit?", Version.NAME, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        setVisible(false);
        for (String id : new ArrayList<>(running.keySet())) stopNow(id);
        dispose();
        System.exit(0);
    }
}
