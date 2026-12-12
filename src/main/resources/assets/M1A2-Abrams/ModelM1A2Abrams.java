// Made with Blockbench 5.2.4
// Exported for Minecraft version 1.17 or later with Mojang mappings
// Paste this class into your mod and generate all required imports


public class M1A2_Abrams<T extends Entity> extends EntityModel<T> {
	// This layer location should be baked with EntityRendererProvider.Context in the entity renderer and passed into this model's constructor
	public static final ModelLayerLocation LAYER_LOCATION = new ModelLayerLocation(new ResourceLocation("modid", "m1a2_abrams"), "main");
	private final ModelPart Vehicle;
	private final ModelPart Hull;
	private final ModelPart Track_L;
	private final ModelPart Skirt_L;
	private final ModelPart Sprocket_L;
	private final ModelPart Idler_L;
	private final ModelPart Track_R;
	private final ModelPart Skirt_R;
	private final ModelPart Sprocket_R;
	private final ModelPart Idler_R;
	private final ModelPart Wheel_L1;
	private final ModelPart Wheel_L2;
	private final ModelPart Wheel_L3;
	private final ModelPart Wheel_L4;
	private final ModelPart Wheel_L5;
	private final ModelPart Wheel_L6;
	private final ModelPart Wheel_L7;
	private final ModelPart Wheel_R1;
	private final ModelPart Wheel_R2;
	private final ModelPart Wheel_R3;
	private final ModelPart Wheel_R4;
	private final ModelPart Wheel_R5;
	private final ModelPart Wheel_R6;
	private final ModelPart Wheel_R7;
	private final ModelPart Turret;
	private final ModelPart Gun;
	private final ModelPart GunBarrel;
	private final ModelPart Barrel_F00;
	private final ModelPart Barrel_F01;
	private final ModelPart Barrel_F02;
	private final ModelPart Barrel_F03;
	private final ModelPart Barrel_F04;
	private final ModelPart Barrel_F05;
	private final ModelPart Barrel_F06;
	private final ModelPart Barrel_F07;
	private final ModelPart Barrel_F08;
	private final ModelPart Barrel_F09;
	private final ModelPart Barrel_F10;
	private final ModelPart Barrel_F11;
	private final ModelPart Hatch_Commander;
	private final ModelPart Hatch_Loader;
	private final ModelPart Cupola_MG;
	private final ModelPart Smoke_L;
	private final ModelPart Smoke_R;
	private final ModelPart Bustle;

	public M1A2_Abrams(ModelPart root) {
		this.Vehicle = root.getChild("Vehicle");
		this.Hull = this.Vehicle.getChild("Hull");
		this.Track_L = this.Vehicle.getChild("Track_L");
		this.Skirt_L = this.Vehicle.getChild("Skirt_L");
		this.Sprocket_L = this.Vehicle.getChild("Sprocket_L");
		this.Idler_L = this.Vehicle.getChild("Idler_L");
		this.Track_R = this.Vehicle.getChild("Track_R");
		this.Skirt_R = this.Vehicle.getChild("Skirt_R");
		this.Sprocket_R = this.Vehicle.getChild("Sprocket_R");
		this.Idler_R = this.Vehicle.getChild("Idler_R");
		this.Wheel_L1 = this.Vehicle.getChild("Wheel_L1");
		this.Wheel_L2 = this.Vehicle.getChild("Wheel_L2");
		this.Wheel_L3 = this.Vehicle.getChild("Wheel_L3");
		this.Wheel_L4 = this.Vehicle.getChild("Wheel_L4");
		this.Wheel_L5 = this.Vehicle.getChild("Wheel_L5");
		this.Wheel_L6 = this.Vehicle.getChild("Wheel_L6");
		this.Wheel_L7 = this.Vehicle.getChild("Wheel_L7");
		this.Wheel_R1 = this.Vehicle.getChild("Wheel_R1");
		this.Wheel_R2 = this.Vehicle.getChild("Wheel_R2");
		this.Wheel_R3 = this.Vehicle.getChild("Wheel_R3");
		this.Wheel_R4 = this.Vehicle.getChild("Wheel_R4");
		this.Wheel_R5 = this.Vehicle.getChild("Wheel_R5");
		this.Wheel_R6 = this.Vehicle.getChild("Wheel_R6");
		this.Wheel_R7 = this.Vehicle.getChild("Wheel_R7");
		this.Turret = this.Vehicle.getChild("Turret");
		this.Gun = this.Turret.getChild("Gun");
		this.GunBarrel = this.Gun.getChild("GunBarrel");
		this.Barrel_F00 = this.GunBarrel.getChild("Barrel_F00");
		this.Barrel_F01 = this.GunBarrel.getChild("Barrel_F01");
		this.Barrel_F02 = this.GunBarrel.getChild("Barrel_F02");
		this.Barrel_F03 = this.GunBarrel.getChild("Barrel_F03");
		this.Barrel_F04 = this.GunBarrel.getChild("Barrel_F04");
		this.Barrel_F05 = this.GunBarrel.getChild("Barrel_F05");
		this.Barrel_F06 = this.GunBarrel.getChild("Barrel_F06");
		this.Barrel_F07 = this.GunBarrel.getChild("Barrel_F07");
		this.Barrel_F08 = this.GunBarrel.getChild("Barrel_F08");
		this.Barrel_F09 = this.GunBarrel.getChild("Barrel_F09");
		this.Barrel_F10 = this.GunBarrel.getChild("Barrel_F10");
		this.Barrel_F11 = this.GunBarrel.getChild("Barrel_F11");
		this.Hatch_Commander = this.Turret.getChild("Hatch_Commander");
		this.Hatch_Loader = this.Turret.getChild("Hatch_Loader");
		this.Cupola_MG = this.Turret.getChild("Cupola_MG");
		this.Smoke_L = this.Turret.getChild("Smoke_L");
		this.Smoke_R = this.Turret.getChild("Smoke_R");
		this.Bustle = this.Turret.getChild("Bustle");
	}

	public static LayerDefinition createBodyLayer() {
		MeshDefinition meshdefinition = new MeshDefinition();
		PartDefinition partdefinition = meshdefinition.getRoot();

		PartDefinition Vehicle = partdefinition.addOrReplaceChild("Vehicle", CubeListBuilder.create(), PartPose.offset(0.0F, 16.0F, 0.0F));

		PartDefinition Hull = Vehicle.addOrReplaceChild("Hull", CubeListBuilder.create().texOffs(0, 0).addBox(-9.0F, -9.5F, -29.0F, 18.0F, 6.3F, 57.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-13.6F, -12.5F, -28.5F, 27.2F, 3.0F, 55.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.0F, -6.75F, -29.0F, 18.0F, 1.15F, 1.05F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.78F, -7.9F, -28.34F, 19.56F, 1.15F, 1.05F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.56F, -9.05F, -27.68F, 21.12F, 1.15F, 1.05F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-11.34F, -10.2F, -27.02F, 22.68F, 1.15F, 1.05F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-12.12F, -11.35F, -26.36F, 24.24F, 1.15F, 1.05F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-12.9F, -12.5F, -25.7F, 25.8F, 1.15F, 1.05F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.0F, -6.2F, -29.6F, 18.0F, 3.0F, 0.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-13.6F, -12.5F, -26.1F, 27.2F, 1.15F, 1.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.0F, -8.0F, 28.0F, 18.0F, 4.8F, 1.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.0F, -12.5F, 27.5F, 20.0F, 4.5F, 1.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.2F, -13.05F, 14.0F, 16.4F, 0.55F, 5.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.2F, -13.05F, 19.6F, 16.4F, 0.55F, 5.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-1.2F, -13.1F, 13.4F, 2.4F, 0.6F, 11.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-11.6F, -13.1F, -10.8F, 23.2F, 0.6F, 29.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(1.8F, -13.15F, -23.2F, 4.4F, 0.65F, 4.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(4.7F, -13.4F, -24.3F, 0.9F, 0.9F, 1.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(3.5F, -13.4F, -24.3F, 0.9F, 0.9F, 1.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(2.3F, -13.4F, -24.3F, 0.9F, 0.9F, 1.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-12.6F, -11.4F, -28.8F, 2.6F, 1.8F, 0.9F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-12.1F, -11.1F, -29.0F, 1.6F, 1.2F, 0.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(10.0F, -11.4F, -28.8F, 2.6F, 1.8F, 0.9F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(10.5F, -11.1F, -29.0F, 1.6F, 1.2F, 0.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-4.6F, -6.4F, -30.2F, 2.0F, 1.8F, 0.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(2.6F, -6.4F, -30.2F, 2.0F, 1.8F, 0.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.6F, -11.8F, 2.0F, 1.0F, 2.0F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(13.6F, -11.8F, 2.0F, 1.0F, 2.0F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-11.4F, -12.9F, -8.0F, 2.0F, 0.4F, 2.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.4F, -12.9F, -8.0F, 2.0F, 0.4F, 2.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.96F, -9.92F, -28.0F, 5.96F, 0.47F, 3.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.0F, -9.92F, -28.0F, 5.96F, 0.47F, 3.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.2F, -10.8F, 28.2F, 2.4F, 1.4F, 0.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(6.8F, -10.8F, 28.2F, 2.4F, 1.4F, 0.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-6.0F, -11.0F, 28.2F, 12.0F, 3.4F, 1.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-6.2F, -11.3F, 28.0F, 12.4F, 0.4F, 1.3F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.96F, -9.92F, 23.8F, 5.96F, 0.47F, 2.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.0F, -9.92F, 23.8F, 5.96F, 0.47F, 2.6F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 8.0F, 0.0F));

		PartDefinition Track_L = Vehicle.addOrReplaceChild("Track_L", CubeListBuilder.create().texOffs(0, 0).addBox(-14.0F, -1.5F, -26.0F, 4.9F, 1.5F, 51.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -7.64F, -23.3F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -7.74F, -15.4F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -7.64F, -7.5F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -7.74F, 0.4F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -7.64F, 8.3F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -7.74F, 16.2F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -1.05F, -26.0F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -2.1F, -25.64F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -3.15F, -25.28F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -4.2F, -24.92F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -5.25F, -24.56F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -6.3F, -24.2F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -1.05F, 23.6F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -2.1F, 23.24F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -3.15F, 22.88F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -4.2F, 22.52F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -5.25F, 22.16F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.0F, -6.3F, 21.8F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 8.0F, 0.0F));

		PartDefinition Skirt_L = Vehicle.addOrReplaceChild("Skirt_L", CubeListBuilder.create().texOffs(0, 0).addBox(-14.96F, -9.5F, -25.0F, 0.9F, 4.3F, 16.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.96F, -9.5F, -8.5F, 0.9F, 4.3F, 16.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-14.96F, -9.5F, 8.0F, 0.9F, 4.3F, 16.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 8.0F, 0.0F));

		PartDefinition Sprocket_L = Vehicle.addOrReplaceChild("Sprocket_L", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.3F, -1.4F, 4.3F, 4.6F, 2.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -2.9F, -1.1F, 4.3F, 5.8F, 2.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.7F, 4.45F, 2.6F, 3.4F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.5F, 25.0F));

		PartDefinition Idler_L = Vehicle.addOrReplaceChild("Idler_L", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.3F, -1.4F, 4.3F, 4.6F, 2.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -2.8F, -1.1F, 4.3F, 5.6F, 2.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.7F, 4.45F, 2.6F, 3.4F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.5F, -26.0F));

		PartDefinition Track_R = Vehicle.addOrReplaceChild("Track_R", CubeListBuilder.create().texOffs(0, 0).addBox(9.1F, -1.5F, -26.0F, 4.9F, 1.5F, 51.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -7.64F, -23.3F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -7.74F, -15.4F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -7.64F, -7.5F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -7.74F, 0.4F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -7.64F, 8.3F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -7.74F, 16.2F, 4.9F, 1.32F, 8.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -1.05F, -26.0F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -2.1F, -25.64F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -3.15F, -25.28F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -4.2F, -24.92F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -5.25F, -24.56F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -6.3F, -24.2F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -1.05F, 23.6F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -2.1F, 23.24F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -3.15F, 22.88F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -4.2F, 22.52F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -5.25F, 22.16F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.1F, -6.3F, 21.8F, 4.9F, 1.05F, 1.4F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 8.0F, 0.0F));

		PartDefinition Skirt_R = Vehicle.addOrReplaceChild("Skirt_R", CubeListBuilder.create().texOffs(0, 0).addBox(14.06F, -9.5F, -25.0F, 0.9F, 4.3F, 16.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(14.06F, -9.5F, -8.5F, 0.9F, 4.3F, 16.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(14.06F, -9.5F, 8.0F, 0.9F, 4.3F, 16.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 8.0F, 0.0F));

		PartDefinition Sprocket_R = Vehicle.addOrReplaceChild("Sprocket_R", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.3F, -1.4F, 4.3F, 4.6F, 2.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -2.9F, -1.1F, 4.3F, 5.8F, 2.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.7F, 4.45F, 2.6F, 3.4F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.5F, 25.0F));

		PartDefinition Idler_R = Vehicle.addOrReplaceChild("Idler_R", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.3F, -1.4F, 4.3F, 4.6F, 2.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -2.8F, -1.1F, 4.3F, 5.6F, 2.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.7F, 4.45F, 2.6F, 3.4F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.5F, -26.0F));

		PartDefinition Wheel_L1 = Vehicle.addOrReplaceChild("Wheel_L1", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, -21.0F));

		PartDefinition Wheel_L2 = Vehicle.addOrReplaceChild("Wheel_L2", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, -14.0F));

		PartDefinition Wheel_L3 = Vehicle.addOrReplaceChild("Wheel_L3", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, -7.0F));

		PartDefinition Wheel_L4 = Vehicle.addOrReplaceChild("Wheel_L4", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, 0.0F));

		PartDefinition Wheel_L5 = Vehicle.addOrReplaceChild("Wheel_L5", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, 7.0F));

		PartDefinition Wheel_L6 = Vehicle.addOrReplaceChild("Wheel_L6", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, 14.0F));

		PartDefinition Wheel_L7 = Vehicle.addOrReplaceChild("Wheel_L7", CubeListBuilder.create().texOffs(0, 0).addBox(-2.2F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.45F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(-11.5F, 4.1F, 21.0F));

		PartDefinition Wheel_R1 = Vehicle.addOrReplaceChild("Wheel_R1", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, -21.0F));

		PartDefinition Wheel_R2 = Vehicle.addOrReplaceChild("Wheel_R2", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, -14.0F));

		PartDefinition Wheel_R3 = Vehicle.addOrReplaceChild("Wheel_R3", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, -7.0F));

		PartDefinition Wheel_R4 = Vehicle.addOrReplaceChild("Wheel_R4", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, 0.0F));

		PartDefinition Wheel_R5 = Vehicle.addOrReplaceChild("Wheel_R5", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, 7.0F));

		PartDefinition Wheel_R6 = Vehicle.addOrReplaceChild("Wheel_R6", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, 14.0F));

		PartDefinition Wheel_R7 = Vehicle.addOrReplaceChild("Wheel_R7", CubeListBuilder.create().texOffs(0, 0).addBox(-2.1F, -2.4F, -1.5F, 4.3F, 4.8F, 3.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.1F, -1.8F, -2.9F, 4.3F, 3.6F, 5.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.0F, -1.3F, -1.05F, 4.45F, 2.6F, 2.1F, new CubeDeformation(0.0F)), PartPose.offset(11.5F, 4.1F, 21.0F));

		PartDefinition Turret = Vehicle.addOrReplaceChild("Turret", CubeListBuilder.create().texOffs(0, 0).addBox(-11.0F, -2.0F, -15.0F, 22.0F, 2.0F, 29.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.6F, -4.6F, -15.0F, 21.2F, 2.6F, 29.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.2F, -7.0F, -14.0F, 20.4F, 2.4F, 27.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.5F, -6.8F, -15.7F, 21.0F, 6.8F, 0.7F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.6F, -5.4F, -15.9F, 4.2F, 5.0F, 6.9F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(6.4F, -5.4F, -15.9F, 4.2F, 5.0F, 6.9F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-3.4F, -5.8F, -16.4F, 6.8F, 4.4F, 1.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(0.8F, -7.25F, -13.9F, 9.2F, 0.35F, 19.7F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-10.0F, -7.25F, -13.9F, 9.2F, 0.35F, 19.7F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(1.0F, -7.3F, 7.4F, 7.6F, 0.35F, 1.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.6F, -7.3F, 7.4F, 7.6F, 0.35F, 1.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(1.0F, -7.3F, 9.6F, 7.6F, 0.35F, 1.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.6F, -7.3F, 9.6F, 7.6F, 0.35F, 1.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-7.8F, -8.9F, -12.4F, 3.6F, 2.0F, 3.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-7.5F, -8.5F, -12.7F, 3.0F, 1.2F, 0.3F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(4.2F, -8.3F, -13.0F, 3.6F, 1.4F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(4.5F, -8.0F, -13.3F, 3.0F, 0.8F, 0.3F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.2F, -8.0F, -3.4F, 6.0F, 1.1F, 6.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-7.6F, -9.2F, -2.8F, 4.8F, 1.2F, 4.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(3.0F, -7.4F, -6.6F, 4.8F, 0.5F, 5.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.0F, -10.6F, 12.4F, 0.4F, 3.7F, 0.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.4F, -13.8F, 13.4F, 0.4F, 6.9F, 0.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(8.0F, -13.8F, 13.4F, 0.4F, 6.9F, 0.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.0F, -7.6F, 12.8F, 1.6F, 0.7F, 1.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(7.4F, -7.6F, 12.8F, 1.6F, 0.7F, 1.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-3.6F, -6.1F, -16.2F, 7.2F, 0.4F, 1.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-7.3F, -9.18F, -2.5F, 4.2F, 0.18F, 4.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(3.3F, -7.38F, -6.3F, 4.2F, 0.1F, 4.8F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, -4.6F, 4.0F));

		PartDefinition Gun = Turret.addOrReplaceChild("Gun", CubeListBuilder.create(), PartPose.offset(0.0F, -3.6F, -15.4F));

		PartDefinition GunBarrel = Gun.addOrReplaceChild("GunBarrel", CubeListBuilder.create().texOffs(0, 0).addBox(-0.75F, -0.75F, -16.35F, 1.5F, 1.5F, 0.45F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 0.0F, -18.6F));

		PartDefinition Barrel_F00 = GunBarrel.addOrReplaceChild("Barrel_F00", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 0.0F, 0.0F));

		PartDefinition Barrel_F01 = GunBarrel.addOrReplaceChild("Barrel_F01", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.5236F));

		PartDefinition Barrel_F02 = GunBarrel.addOrReplaceChild("Barrel_F02", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0472F));

		PartDefinition Barrel_F03 = GunBarrel.addOrReplaceChild("Barrel_F03", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.5708F));

		PartDefinition Barrel_F04 = GunBarrel.addOrReplaceChild("Barrel_F04", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 2.0944F));

		PartDefinition Barrel_F05 = GunBarrel.addOrReplaceChild("Barrel_F05", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 2.618F));

		PartDefinition Barrel_F06 = GunBarrel.addOrReplaceChild("Barrel_F06", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 3.1416F));

		PartDefinition Barrel_F07 = GunBarrel.addOrReplaceChild("Barrel_F07", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 3.6652F));

		PartDefinition Barrel_F08 = GunBarrel.addOrReplaceChild("Barrel_F08", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 4.1888F));

		PartDefinition Barrel_F09 = GunBarrel.addOrReplaceChild("Barrel_F09", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 4.7124F));

		PartDefinition Barrel_F10 = GunBarrel.addOrReplaceChild("Barrel_F10", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 5.236F));

		PartDefinition Barrel_F11 = GunBarrel.addOrReplaceChild("Barrel_F11", CubeListBuilder.create().texOffs(0, 0).addBox(-0.3006F, -1.1F, -14.5F, 0.6013F, 0.32F, 33.1F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.4236F, -1.55F, -2.0F, 0.8473F, 0.38F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.328F, -1.2F, -16.4F, 0.6559F, 0.34F, 1.9F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 5.7596F));

		PartDefinition Hatch_Commander = Turret.addOrReplaceChild("Hatch_Commander", CubeListBuilder.create().texOffs(0, 0).addBox(-2.3F, -0.45F, -4.6F, 4.6F, 0.45F, 4.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(1.1F, -0.8F, -3.8F, 0.9F, 0.35F, 0.9F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-2.2F, -0.75F, -3.4F, 0.8F, 0.3F, 1.6F, new CubeDeformation(0.0F)), PartPose.offset(-5.2F, -9.2F, 2.0F));

		PartDefinition Hatch_Loader = Turret.addOrReplaceChild("Hatch_Loader", CubeListBuilder.create().texOffs(0, 0).addBox(-2.4F, -0.45F, -5.4F, 4.8F, 0.45F, 5.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(1.0F, -0.9F, -4.2F, 1.0F, 0.45F, 1.0F, new CubeDeformation(0.0F)), PartPose.offset(5.4F, -7.4F, -1.2F));

		PartDefinition Cupola_MG = Turret.addOrReplaceChild("Cupola_MG", CubeListBuilder.create().texOffs(0, 0).addBox(-5.8F, -22.8F, 5.2F, 1.2F, 1.0F, 1.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-6.1F, -23.7F, 3.4F, 1.8F, 0.9F, 2.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-5.4F, -23.5F, -1.6F, 0.4F, 0.4F, 5.0F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-7.4F, -23.6F, 3.8F, 1.3F, 1.0F, 1.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-4.6F, -23.4F, 4.4F, 0.6F, 0.5F, 1.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 12.6F, -4.0F));

		PartDefinition Smoke_L = Turret.addOrReplaceChild("Smoke_L", CubeListBuilder.create().texOffs(0, 0).addBox(-0.1F, -1.3F, -0.9F, 1.35F, 1.7F, 1.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(0.65F, -0.5F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(0.65F, -1.1F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.1F, -0.5F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.1F, -1.1F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(10.6F, -2.4F, -10.4F, -0.4363F, 0.0F, 0.0F));

		PartDefinition Smoke_R = Turret.addOrReplaceChild("Smoke_R", CubeListBuilder.create().texOffs(0, 0).addBox(-1.25F, -1.3F, -0.9F, 1.35F, 1.7F, 1.8F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-1.25F, -0.5F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-1.25F, -1.1F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.5F, -0.5F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-0.5F, -1.1F, -3.4F, 0.6F, 0.5F, 3.6F, new CubeDeformation(0.0F)), PartPose.offsetAndRotation(-10.6F, -2.4F, -10.4F, -0.4363F, 0.0F, 0.0F));

		PartDefinition Bustle = Turret.addOrReplaceChild("Bustle", CubeListBuilder.create().texOffs(0, 0).addBox(-9.6F, -13.8F, 18.0F, 19.2F, 0.4F, 5.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.7F, -17.75F, 18.0F, 19.4F, 0.35F, 0.5F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.7F, -17.75F, 23.1F, 19.4F, 0.35F, 0.5F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.3F, -17.75F, 18.0F, 0.4F, 0.35F, 5.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.7F, -17.75F, 18.0F, 0.4F, 0.35F, 5.6F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(1.2F, -15.6F, 18.6F, 7.2F, 1.8F, 4.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-8.4F, -15.9F, 18.6F, 7.8F, 2.1F, 4.2F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.28F, -17.75F, 17.98F, 0.44F, 4.35F, 0.44F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.72F, -17.75F, 17.98F, 0.44F, 4.35F, 0.44F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(9.28F, -17.75F, 23.18F, 0.44F, 4.35F, 0.44F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.72F, -17.75F, 23.18F, 0.44F, 4.35F, 0.44F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.7F, -15.6F, 18.0F, 19.4F, 0.3F, 0.4F, new CubeDeformation(0.0F))
		.texOffs(0, 0).addBox(-9.7F, -15.6F, 23.2F, 19.4F, 0.3F, 0.4F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 12.6F, -4.0F));

		return LayerDefinition.create(meshdefinition, 512, 512);
	}

	@Override
	public void setupAnim(Entity entity, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {

	}

	@Override
	public void renderToBuffer(PoseStack poseStack, VertexConsumer vertexConsumer, int packedLight, int packedOverlay, float red, float green, float blue, float alpha) {
		Vehicle.render(poseStack, vertexConsumer, packedLight, packedOverlay, red, green, blue, alpha);
	}
}